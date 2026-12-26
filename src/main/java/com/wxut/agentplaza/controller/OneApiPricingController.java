package com.wxut.agentplaza.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.dto.ModelQueryDTO;
import com.wxut.agentplaza.service.ModelService;
import com.wxut.agentplaza.vo.ModelVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OneAPI 模型广场（/v2/oneapi/pricing）数据整合接口。
 *
 * OneAPI 自带 /api/pricing 只返回「已配置渠道并可路由」的模型（abilities 驱动）；
 * 本接口在 OneAPI 原始响应基础上合入 AI 中台模型广场的全部模型（未配置渠道的模型补
 * 名称/描述/标签/厂商/端点类型，不伪造价格，前端显示为 -）。186 nginx 将
 * /v2/oneapi/api/pricing 精确反代到本接口，OneAPI 代码与配置零改动。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class OneApiPricingController {

    static final String UPSTREAM_PRICING_URL = "http://210.28.144.245:8083/api/pricing";
    static final String RATIO_CONFIG_URL = "http://210.28.144.245:8083/api/ratio_config";

    private final ModelService modelService;
    private final ObjectMapper objectMapper;

    @GetMapping("/api/v1/models/oneapi-pricing")
    public Map<String, Object> mergedPricing() {
        return mergePricing(fetchUpstreamPricing(), fetchPlazaModels(), fetchRatioConfig());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchUpstreamPricing() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(UPSTREAM_PRICING_URL).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                log.warn("OneAPI pricing upstream HTTP {}", code);
                return null;
            }
            try (InputStream in = conn.getInputStream()) {
                Object parsed = objectMapper.readValue(in, Map.class);
                return parsed instanceof Map ? (Map<String, Object>) parsed : null;
            }
        } catch (Exception e) {
            log.warn("OneAPI pricing upstream unavailable: {}", e.toString());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchRatioConfig() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(RATIO_CONFIG_URL).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                log.warn("OneAPI ratio_config upstream HTTP {}", code);
                return null;
            }
            try (InputStream in = conn.getInputStream()) {
                Object parsed = objectMapper.readValue(in, Map.class);
                return parsed instanceof Map ? (Map<String, Object>) parsed : null;
            }
        } catch (Exception e) {
            log.warn("OneAPI ratio_config upstream unavailable: {}", e.toString());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private List<ModelVO> fetchPlazaModels() {
        List<ModelVO> records = new ArrayList<>();
        // 与模型广场一致：通用模型在前、垂类模型在后
        for (String category : new String[]{"general", "vertical"}) {
            try {
                ModelQueryDTO query = new ModelQueryDTO();
                query.setCategory(category);
                query.setPage(1);
                query.setSize(500);
                PageResult<ModelVO> page = modelService.search(query);
                if (page != null && page.getRecords() != null) {
                    records.addAll(page.getRecords());
                }
            } catch (Exception e) {
                log.warn("Model plaza query failed for category {}: {}", category, e.toString());
            }
        }
        return records;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mergePricing(Map<String, Object> base, List<ModelVO> plaza) {
        return mergePricing(base, plaza, null);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mergePricing(Map<String, Object> base, List<ModelVO> plaza,
                                            Map<String, Object> ratioConfig) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (base != null) {
            result.putAll(base);
        }
        result.put("success", Boolean.TRUE);

        Map<String, Object> usableGroup = new LinkedHashMap<>();
        if (result.get("usable_group") instanceof Map) {
            usableGroup.putAll((Map<String, Object>) result.get("usable_group"));
        }
        if (usableGroup.isEmpty()) {
            usableGroup.put("default", "Default group");
        }
        result.put("usable_group", usableGroup);

        Map<String, Object> groupRatio = new LinkedHashMap<>();
        if (result.get("group_ratio") instanceof Map) {
            groupRatio.putAll((Map<String, Object>) result.get("group_ratio"));
        }
        for (String group : usableGroup.keySet()) {
            if (!groupRatio.containsKey(group)) {
                groupRatio.put(group, 1);
            }
        }
        result.put("group_ratio", groupRatio);

        if (!(result.get("supported_endpoint") instanceof Map)) {
            Map<String, Object> endpoints = new LinkedHashMap<>();
            Map<String, Object> openai = new LinkedHashMap<>();
            openai.put("path", "/v1/chat/completions");
            openai.put("method", "POST");
            endpoints.put("openai", openai);
            result.put("supported_endpoint", endpoints);
        }
        if (!(result.get("auto_groups") instanceof List)) {
            result.put("auto_groups", new ArrayList<>());
        }
        Object versionObj = result.get("pricing_version");
        String pricingVersion = versionObj != null ? versionObj.toString() : "square-merged";

        List<Map<String, Object>> vendors = new ArrayList<>();
        if (result.get("vendors") instanceof List) {
            for (Object v : (List<Object>) result.get("vendors")) {
                if (v instanceof Map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    copy.putAll((Map<String, Object>) v);
                    vendors.add(copy);
                }
            }
        }
        Map<String, Integer> vendorIdByName = new LinkedHashMap<>();
        int maxVendorId = 0;
        for (Map<String, Object> vendor : vendors) {
            Object idObj = vendor.get("id");
            if (idObj instanceof Number) {
                int id = ((Number) idObj).intValue();
                if (id > maxVendorId) {
                    maxVendorId = id;
                }
            }
            Object nameObj = vendor.get("name");
            Object idObj2 = vendor.get("id");
            if (nameObj != null && idObj2 instanceof Number) {
                vendorIdByName.put(nameObj.toString(), ((Number) idObj2).intValue());
            }
        }

        Map<String, Map<String, Object>> baseModels = new LinkedHashMap<>();
        if (result.get("data") instanceof List) {
            for (Object o : (List<Object>) result.get("data")) {
                if (o instanceof Map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    copy.putAll((Map<String, Object>) o);
                    Object nameObj = copy.get("model_name");
                    if (nameObj != null) {
                        baseModels.put(nameObj.toString(), copy);
                    }
                }
            }
        }

        Map<?, ?> ratioData = null;
        if (ratioConfig != null) {
            Object dataObj = ratioConfig.get("data");
            if (dataObj instanceof Map) {
                ratioData = (Map<?, ?>) dataObj;
            } else {
                ratioData = ratioConfig;
            }
        }
        Map<?, ?> modelRatioMap = mapField(ratioData, "model_ratio");
        Map<?, ?> completionRatioMap = mapField(ratioData, "completion_ratio");
        Map<?, ?> modelPriceMap = mapField(ratioData, "model_price");

        List<String> groupNames = new ArrayList<>(usableGroup.keySet());
        List<Map<String, Object>> mergedData = new ArrayList<>();
        List<String> recommended = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        if (plaza != null) {
            for (ModelVO vo : plaza) {
                if (vo == null || vo.getName() == null || vo.getName().trim().isEmpty()) {
                    continue;
                }
                String name = vo.getName();
                if (!seen.add(name)) {
                    continue;
                }
                Map<String, Object> item = baseModels.containsKey(name)
                        ? new LinkedHashMap<>(baseModels.get(name))
                        : new LinkedHashMap<>();
                String provider = vo.getProvider() != null && !vo.getProvider().trim().isEmpty()
                        ? vo.getProvider() : "其他";
                Integer vendorId = vendorIdByName.get(provider);
                if (vendorId == null) {
                    vendorId = ++maxVendorId;
                    vendorIdByName.put(provider, vendorId);
                    Map<String, Object> vendor = new LinkedHashMap<>();
                    vendor.put("id", vendorId);
                    vendor.put("name", provider);
                    vendors.add(vendor);
                }
                if (!item.containsKey("model_name")) {
                    item.put("model_name", name);
                }
                item.put("description", vo.getDescription() != null ? vo.getDescription() : "");
                item.put("tags", buildTags(vo));
                item.put("vendor_id", vendorId);
                if (!item.containsKey("quota_type")) {
                    item.put("quota_type", 0);
                }
                if (!item.containsKey("enable_groups")) {
                    item.put("enable_groups", new ArrayList<>(groupNames));
                }
                if (!item.containsKey("supported_endpoint_types")) {
                    item.put("supported_endpoint_types", inferEndpointTypes(vo));
                }
                if (!item.containsKey("pricing_version")) {
                    item.put("pricing_version", pricingVersion);
                }
                if (vo.getReleaseDate() != null && !vo.getReleaseDate().trim().isEmpty()
                        && !item.containsKey("release_date")) {
                    item.put("release_date", vo.getReleaseDate());
                }
                applyPricing(item, name, modelRatioMap, completionRatioMap, modelPriceMap);
                mergedData.add(item);
                recommended.add(name);
            }
        }
        for (Map.Entry<String, Map<String, Object>> entry : baseModels.entrySet()) {
            if (seen.add(entry.getKey())) {
                mergedData.add(entry.getValue());
                recommended.add(entry.getKey());
            }
        }
        result.put("data", mergedData);
        result.put("vendors", vendors);

        Map<String, Object> modelOrder = new LinkedHashMap<>();
        if (result.get("model_order") instanceof Map) {
            modelOrder.putAll((Map<String, Object>) result.get("model_order"));
        }
        if (!(modelOrder.get("requests") instanceof List)) {
            modelOrder.put("requests", new ArrayList<>());
        }
        if (!(modelOrder.get("tokens") instanceof List)) {
            modelOrder.put("tokens", new ArrayList<>());
        }
        modelOrder.put("recommended", recommended);
        result.put("model_order", modelOrder);
        if (!result.containsKey("pricing_version")) {
            result.put("pricing_version", pricingVersion);
        }
        return result;
    }

    private static Map<?, ?> mapField(Map<?, ?> map, String key) {
        if (map == null) {
            return null;
        }
        Object value = map.get(key);
        return value instanceof Map ? (Map<?, ?>) value : null;
    }

    private static void applyPricing(Map<String, Object> item, String name,
                                     Map<?, ?> modelRatioMap, Map<?, ?> completionRatioMap,
                                     Map<?, ?> modelPriceMap) {
        if (modelPriceMap != null && modelPriceMap.containsKey(name)) {
            item.put("quota_type", 1);
            item.put("model_price", modelPriceMap.get(name));
            item.remove("model_ratio");
            item.remove("completion_ratio");
            return;
        }
        if (modelRatioMap != null && modelRatioMap.containsKey(name)) {
            item.put("quota_type", 0);
            item.put("model_ratio", modelRatioMap.get(name));
            Object completionRatio = completionRatioMap != null ? completionRatioMap.get(name) : null;
            item.put("completion_ratio", completionRatio != null ? completionRatio : 1);
            if (!item.containsKey("model_price")) {
                item.put("model_price", 0);
            }
        }
    }

    private static String buildTags(ModelVO vo) {
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        if (vo.getType() != null && !vo.getType().trim().isEmpty()) {
            tags.add(vo.getType().trim());
        }
        if (vo.getTags() != null) {
            for (String tag : vo.getTags()) {
                if (tag != null && !tag.trim().isEmpty()) {
                    tags.add(tag.trim());
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String tag : tags) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(tag);
        }
        return sb.toString();
    }

    private static List<String> inferEndpointTypes(ModelVO vo) {
        String type = vo.getType() != null ? vo.getType().toLowerCase() : "";
        String name = vo.getName() != null ? vo.getName().toLowerCase() : "";
        if (type.contains("rerank") || name.contains("rerank")) {
            return Collections.singletonList("jina-rerank");
        }
        if (type.contains("嵌入") || type.contains("embed") || name.contains("embedding")) {
            return Collections.singletonList("embeddings");
        }
        if (type.contains("图片生成") || name.contains("image")) {
            return Collections.singletonList("image-generation");
        }
        if (type.contains("视频生成") || name.contains("video")) {
            return Collections.singletonList("openai-video");
        }
        return Collections.singletonList("openai");
    }
}
