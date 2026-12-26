package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.vo.ModelVO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** AI 中台模型广场数据合并进 OneAPI /api/pricing 响应。 */
class OneApiPricingControllerTest {

    private ModelVO model(long id, String name, String provider, String type, String description, List<String> tags) {
        ModelVO vo = new ModelVO();
        vo.setId(id);
        vo.setName(name);
        vo.setProvider(provider);
        vo.setType(type);
        vo.setDescription(description);
        vo.setTags(tags);
        return vo;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> baseResponse() {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("success", true);
        Map<String, Object> vendor1 = new LinkedHashMap<>();
        vendor1.put("id", 2);
        vendor1.put("name", "DeepSeek");
        base.put("vendors", new ArrayList<>(Collections.singletonList(vendor1)));

        Map<String, Object> priced = new LinkedHashMap<>();
        priced.put("model_name", "DeepSeek-V4.1-Flash-1017");
        priced.put("description", "old");
        priced.put("tags", "old-tag");
        priced.put("vendor_id", 2);
        priced.put("quota_type", 0);
        priced.put("model_ratio", 0.27);
        priced.put("completion_ratio", 2);
        priced.put("enable_groups", new ArrayList<>(Collections.singletonList("default")));
        priced.put("supported_endpoint_types", new ArrayList<>(Collections.singletonList("openai")));
        priced.put("pricing_version", "v1");
        base.put("data", new ArrayList<>(Collections.singletonList(priced)));

        base.put("usable_group", new LinkedHashMap<>(Collections.singletonMap("default", "Default group")));
        base.put("group_ratio", new LinkedHashMap<>(Collections.singletonMap("default", 1)));
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("recommended", new ArrayList<>());
        order.put("requests", new ArrayList<>());
        order.put("tokens", new ArrayList<>());
        base.put("model_order", order);
        base.put("pricing_version", "server-version");
        return base;
    }

    @Test
    @SuppressWarnings("unchecked")
    void merge_keeps_existing_pricing_and_adds_plaza_models() {
        ModelVO existing = model(1, "DeepSeek-V4.1-Flash-1017", "DeepSeek", "文本生成", "新版描述",
                Arrays.asList("云端模型"));
        ModelVO added = model(2, "GLM-5.3", "智谱AI", "文本生成", "智谱模型",
                Arrays.asList("云端模型", "文本生成"));

        Map<String, Object> out = OneApiPricingController.mergePricing(baseResponse(),
                Arrays.asList(existing, added));

        assertEquals(true, out.get("success"));
        List<Map<String, Object>> data = (List<Map<String, Object>>) out.get("data");
        assertEquals(2, data.size());
        Map<String, Object> first = data.get(0);
        assertEquals("DeepSeek-V4.1-Flash-1017", first.get("model_name"));
        assertEquals(0.27, first.get("model_ratio"));
        assertEquals(2, first.get("completion_ratio"));
        assertEquals("新版描述", first.get("description"));
        assertEquals("文本生成,云端模型", first.get("tags"));
        assertEquals(2, first.get("vendor_id"));

        Map<String, Object> second = data.get(1);
        assertEquals("GLM-5.3", second.get("model_name"));
        assertEquals("智谱模型", second.get("description"));
        assertEquals("文本生成,云端模型", second.get("tags"));
        assertEquals(0, second.get("quota_type"));
        assertFalse(second.containsKey("model_ratio"), "未定价模型不应有 model_ratio，前端渲染为 -");
        assertFalse(second.containsKey("completion_ratio"));
        assertEquals(Collections.singletonList("default"), second.get("enable_groups"));
        assertEquals(Collections.singletonList("openai"), second.get("supported_endpoint_types"));
        assertTrue(second.get("vendor_id") instanceof Integer);

        // 新厂商自动补 vendors，且沿用已有厂商配对
        List<Map<String, Object>> vendors = (List<Map<String, Object>>) out.get("vendors");
        assertEquals(2, vendors.size());
        assertEquals("智谱AI", vendors.get(1).get("name"));

        // 推荐顺序与广场顺序一致
        Map<String, Object> order = (Map<String, Object>) out.get("model_order");
        assertEquals(Arrays.asList("DeepSeek-V4.1-Flash-1017", "GLM-5.3"), order.get("recommended"));
        assertEquals("server-version", out.get("pricing_version"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void merge_handles_empty_upstream_with_default_groups() {
        ModelVO local = model(9, "deepseek-r1-70b-int4", "校园智算一体机", "推理", "本地部署",
                Arrays.asList("本地部署", "校园免费"));
        Map<String, Object> out = OneApiPricingController.mergePricing(null,
                Collections.singletonList(local));
        assertTrue(((List<?>) out.get("data")).size() == 1);
        Map<String, Object> model = ((List<Map<String, Object>>) out.get("data")).get(0);
        assertEquals("推理,本地部署,校园免费", model.get("tags"));
        Map<String, Object> usable = (Map<String, Object>) out.get("usable_group");
        assertTrue(usable.containsKey("default"));
        Map<String, Object> ratios = (Map<String, Object>) out.get("group_ratio");
        assertEquals(1, ratios.get("default"));
        List<Map<String, Object>> vendors = (List<Map<String, Object>>) out.get("vendors");
        assertEquals("校园智算一体机", vendors.get(0).get("name"));
        assertEquals(Collections.singletonList("default"), model.get("enable_groups"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void merge_infers_endpoint_types_and_preserves_unmatched_base_models() {
        ModelVO embed = model(1, "qwen3-embedding-4b", "校园智算一体机", "嵌入", "", Collections.emptyList());
        ModelVO rerank = model(2, "bge-reranker-v2-m3", "BAAI", "Reranker", "", null);
        Map<String, Object> base = baseResponse();
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("model_name", "legacy-model");
        extra.put("quota_type", 0);
        ((List<Map<String, Object>>) base.get("data")).add(extra);

        Map<String, Object> out = OneApiPricingController.mergePricing(base,
                Arrays.asList(embed, rerank));

        List<Map<String, Object>> data = (List<Map<String, Object>>) out.get("data");
        assertEquals(4, data.size());
        assertEquals(Collections.singletonList("embeddings"), data.get(0).get("supported_endpoint_types"));
        assertEquals(Collections.singletonList("jina-rerank"), data.get(1).get("supported_endpoint_types"));
        assertEquals("Reranker", data.get(1).get("tags"));
        assertEquals("legacy-model", data.get(3).get("model_name"));
        Map<String, Object> order = (Map<String, Object>) out.get("model_order");
        List<String> rec = (List<String>) order.get("recommended");
        assertEquals(Arrays.asList("qwen3-embedding-4b", "bge-reranker-v2-m3", "DeepSeek-V4.1-Flash-1017", "legacy-model"), rec);
    }
    @Test
    @SuppressWarnings("unchecked")
    void merge_applies_oneapi_ratio_config_to_plaza_models() {
        ModelVO gpt = model(1, "GLM-5.3", "智谱AI", "文本生成", "智谱模型", Arrays.asList("云端模型"));
        ModelVO image = model(2, "Qwen-Image-3.0-Pro", "阿里云", "图片生成", "生图模型", Arrays.asList("云端模型"));
        ModelVO free = model(3, "GLM-OCR", "智谱AI", "图片理解", "OCR 模型", Arrays.asList("云端模型"));

        Map<String, Object> ratioConfig = new LinkedHashMap<>();
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> modelRatio = new LinkedHashMap<>();
        modelRatio.put("GLM-5.3", 0.06849315);
        Map<String, Object> completionRatio = new LinkedHashMap<>();
        completionRatio.put("GLM-5.3", 14);
        Map<String, Object> modelPrice = new LinkedHashMap<>();
        modelPrice.put("Qwen-Image-3.0-Pro", 0.03424658);
        data.put("model_ratio", modelRatio);
        data.put("completion_ratio", completionRatio);
        data.put("model_price", modelPrice);
        ratioConfig.put("success", true);
        ratioConfig.put("data", data);

        Map<String, Object> out = OneApiPricingController.mergePricing(null,
                Arrays.asList(gpt, image, free), ratioConfig);
        List<Map<String, Object>> items = (List<Map<String, Object>>) out.get("data");
        Map<String, Object> gptItem = items.get(0);
        assertEquals(0, gptItem.get("quota_type"));
        assertEquals(0.06849315, gptItem.get("model_ratio"));
        assertEquals(14, gptItem.get("completion_ratio"));

        Map<String, Object> imageItem = items.get(1);
        assertEquals(1, imageItem.get("quota_type"));
        assertEquals(0.03424658, imageItem.get("model_price"));
        assertFalse(imageItem.containsKey("model_ratio"));

        Map<String, Object> freeItem = items.get(2);
        assertFalse(freeItem.containsKey("model_ratio"));
        assertFalse(freeItem.containsKey("model_price"));
    }

}
