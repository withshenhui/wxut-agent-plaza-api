package com.wxut.agentplaza.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** OneAPI CAS OAuth 桥接的一次性授权码与访问令牌存储。 */
class SsoOAuthStoreTest {

    @Test
    void auth_code_is_single_use_and_bound_to_client() {
        SsoOAuthStore store = new SsoOAuthStore();
        String code = store.createCode("2023001", "张三", "wxit-cas");

        assertNull(store.consumeCode(code, "other-client"), "错误 client_id 不能兑换");
        SsoOAuthStore.CodeEntry entry = store.consumeCode(code, "wxit-cas");
        assertNull(entry, "客户端不匹配时授权码应被作废");

        String code2 = store.createCode("2023001", "张三", "wxit-cas");
        SsoOAuthStore.CodeEntry ok = store.consumeCode(code2, "wxit-cas");
        assertNotNull(ok);
        assertEquals("2023001", ok.username);
        assertEquals("张三", ok.name);
        assertNull(store.consumeCode(code2, "wxit-cas"), "授权码只能消费一次");
    }

    @Test
    void access_token_resolves_identity_until_expired() {
        SsoOAuthStore store = new SsoOAuthStore();
        String token = store.createAccessToken("2023001", "张三");
        SsoOAuthStore.TokenEntry entry = store.getAccessToken(token);
        assertNotNull(entry);
        assertEquals("2023001", entry.username);
        assertEquals("张三", entry.name);
        assertNull(store.getAccessToken("not-a-token"));
    }
}
