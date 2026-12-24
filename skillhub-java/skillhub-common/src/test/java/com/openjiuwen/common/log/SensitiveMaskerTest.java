package com.openjiuwen.common.log;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 敏感信息脱敏测试。
 */
class SensitiveMaskerTest {

    @Test
    void shouldMaskSingleValuesByType() {
        assertThat(SensitiveMasker.mask(MaskType.PHONE, "13812345678")).isEqualTo("138****5678");
        assertThat(SensitiveMasker.mask(MaskType.EMAIL, "alice@example.com")).isEqualTo("a***@example.com");
        assertThat(SensitiveMasker.mask(MaskType.ID_CARD, "110101199001011234")).isEqualTo("110101********1234");
        assertThat(SensitiveMasker.mask(MaskType.NAME, "张三")).isEqualTo("张*");
        assertThat(SensitiveMasker.mask(MaskType.SECRET, "Abc123!")).isEqualTo("******");
        assertThat(SensitiveMasker.mask(MaskType.SECRET, "sk-1234567890abcdef")).isEqualTo("sk-1****cdef");
    }

    @Test
    void shouldMaskSensitiveKeyValuesAndPersonalInfoInText() {
        String text = "password=Abc123! token: abc.def.ghi phone=13812345678 "
                + "email=alice@example.com idCard=110101199001011234 "
                + "{\"apiKey\":\"sk-live-1234567890\"}";

        String masked = SensitiveMasker.maskText(text);

        assertThat(masked).doesNotContain("Abc123!");
        assertThat(masked).doesNotContain("abc.def.ghi");
        assertThat(masked).doesNotContain("13812345678");
        assertThat(masked).doesNotContain("alice@example.com");
        assertThat(masked).doesNotContain("110101199001011234");
        assertThat(masked).doesNotContain("sk-live-1234567890");
        assertThat(masked).contains("138****5678");
        assertThat(masked).contains("a***@example.com");
    }

    @Test
    void shouldMaskAnnotatedAndSensitiveNamedFields() {
        DemoParent parent = new DemoParent();
        parent.phone = "13812345678";
        parent.password = "P@ssw0rd!";
        parent.name = "张三";
        parent.nested = new DemoNested();
        parent.nested.email = "alice@example.com";
        parent.nested.extra = Map.of("token", "secret-token-value", "normal", "visible");

        String log = SensitiveLogMasker.toLogString(parent);

        assertThat(log).doesNotContain("13812345678");
        assertThat(log).doesNotContain("P@ssw0rd!");
        assertThat(log).doesNotContain("alice@example.com");
        assertThat(log).doesNotContain("secret-token-value");
        assertThat(log).contains("138****5678");
        assertThat(log).contains("name=张三");
        assertThat(log).contains("normal=visible");
    }

    @Test
    void shouldHandleNullAndCycle() {
        assertThat(SensitiveLogMasker.toLogString(null)).isEqualTo("null");
        CycleNode node = new CycleNode();
        node.name = "loop";
        node.self = node;

        String log = SensitiveLogMasker.toLogString(node);

        assertThat(log).contains("<cycle>");
    }

    static class DemoParent {
        @Sensitive(MaskType.PHONE)
        private String phone;
        private String password;
        private String name;
        private DemoNested nested;
    }

    static class DemoNested {
        @Sensitive(MaskType.EMAIL)
        private String email;
        private Map<String, Object> extra;
    }

    static class CycleNode {
        private String name;
        private CycleNode self;
    }
}
