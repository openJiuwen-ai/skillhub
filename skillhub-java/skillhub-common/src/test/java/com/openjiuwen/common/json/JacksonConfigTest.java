package com.openjiuwen.common.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.common.enums.AssetType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Jackson 全局序列化规则测试。
 */
class JacksonConfigTest {

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        Jackson2ObjectMapperBuilder builder = Jackson2ObjectMapperBuilder.json();
        new JacksonConfig().skillHubJackson2ObjectMapperBuilderCustomizer().customize(builder);
        mapper = builder.build();
    }

    @Test
    void shouldSerializeLongAsStringAndKeepPrimitiveLongNumeric() throws Exception {
        JsonPayload payload = new JsonPayload();
        payload.setId(1234567890123456789L);
        payload.setCount(1234567890123456789L);

        String json = mapper.writeValueAsString(payload);

        assertThat(json).contains("\"id\":\"1234567890123456789\"");
        assertThat(json).contains("\"count\":1234567890123456789");
    }

    @Test
    void shouldUseUnifiedDateTimeFormat() throws Exception {
        JsonPayload payload = new JsonPayload();
        payload.setLocalDateTime(LocalDateTime.of(2026, 12, 16, 15, 51, 23));
        payload.setLocalDate(LocalDate.of(2026, 12, 16));
        payload.setLocalTime(LocalTime.of(15, 51, 23));
        payload.setCreatedAt(new Date(0L));

        String json = mapper.writeValueAsString(payload);

        assertThat(json).contains("\"localDateTime\":\"2026-12-16 15:51:23\"");
        assertThat(json).contains("\"localDate\":\"2026-12-16\"");
        assertThat(json).contains("\"localTime\":\"15:51:23\"");
        assertThat(json).contains("\"createdAt\":\"1970-01-01 08:00:00\"");

        JsonPayload parsed = mapper.readValue(json, JsonPayload.class);
        assertThat(parsed.getLocalDateTime()).isEqualTo(LocalDateTime.of(2026, 12, 16, 15, 51, 23));
        assertThat(parsed.getLocalDate()).isEqualTo(LocalDate.of(2026, 12, 16));
        assertThat(parsed.getLocalTime()).isEqualTo(LocalTime.of(15, 51, 23));
    }

    @Test
    void shouldSerializeEnumByNameAndKeepNullFields() throws Exception {
        JsonPayload payload = new JsonPayload();
        payload.setStatus(Status.APPROVED);

        String json = mapper.writeValueAsString(payload);

        assertThat(json).contains("\"status\":\"APPROVED\"");
        assertThat(json).contains("\"nullField\":null");
    }

    @Test
    void shouldIgnoreUnknownFieldsAndAcceptStringLong() throws Exception {
        JsonPayload payload = mapper.readValue(
                "{\"id\":\"1234567890123456789\",\"unknownField\":\"ignored\"}", JsonPayload.class);

        assertThat(payload.getId()).isEqualTo(1234567890123456789L);
    }

    @Test
    void shouldRejectUnknownEnumValue() {
        assertThatThrownBy(() -> mapper.readValue("{\"status\":\"UNKNOWN\"}", JsonPayload.class))
                .hasMessageContaining("UNKNOWN");
    }

    @Test
    void shouldSerializeStringCodeEnumByCode() throws Exception {
        JsonPayload payload = new JsonPayload();
        payload.setAssetType(AssetType.AGENT_PLUGIN);

        String json = mapper.writeValueAsString(payload);

        assertThat(json).contains("\"assetType\":\"agent-plugin\"");
        JsonPayload parsed = mapper.readValue("{\"assetType\":\"agent-plugin\"}", JsonPayload.class);
        assertThat(parsed.getAssetType()).isEqualTo(AssetType.AGENT_PLUGIN);
        assertThatThrownBy(() -> mapper.readValue("{\"assetType\":\"unknown\"}", JsonPayload.class))
                .hasMessageContaining("unknown");
    }

    enum Status {
        DRAFT, APPROVED
    }

    static class JsonPayload {
        private Long id;
        private long count;
        private LocalDateTime localDateTime;
        private LocalDate localDate;
        private LocalTime localTime;
        private Date createdAt;
        private String nullField;
        private Status status;
        private AssetType assetType;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public long getCount() {
            return count;
        }

        public void setCount(long count) {
            this.count = count;
        }

        public LocalDateTime getLocalDateTime() {
            return localDateTime;
        }

        public void setLocalDateTime(LocalDateTime localDateTime) {
            this.localDateTime = localDateTime;
        }

        public LocalDate getLocalDate() {
            return localDate;
        }

        public void setLocalDate(LocalDate localDate) {
            this.localDate = localDate;
        }

        public LocalTime getLocalTime() {
            return localTime;
        }

        public void setLocalTime(LocalTime localTime) {
            this.localTime = localTime;
        }

        public Date getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(Date createdAt) {
            this.createdAt = createdAt;
        }

        public String getNullField() {
            return nullField;
        }

        public void setNullField(String nullField) {
            this.nullField = nullField;
        }

        public Status getStatus() {
            return status;
        }

        public void setStatus(Status status) {
            this.status = status;
        }

        public AssetType getAssetType() {
            return assetType;
        }

        public void setAssetType(AssetType assetType) {
            this.assetType = assetType;
        }
    }
}
