package com.openjiuwen.common.redis;

import com.openjiuwen.common.publication.DraftCleanupRequestedEvent;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.assertj.core.api.Assertions.*;

/** Redis键是跨版本共享的数据契约；迁移常量不能切换锁、队列、保护期或索引指针的实际名称。 */
class RedisKeyConstantsTest {
    /** 固定键及ShedLock输入前缀必须保持旧工具生成的逐字符值。 */
    @Test void sharedKeysKeepTheirExistingValues() {
        assertThat(SearchRedisKeys.CURRENT).isEqualTo("skillhub:search:index:current");
        assertThat(SearchRedisKeys.RELOAD_TOPIC).isEqualTo("skillhub:search:index:reload");
        assertThat(SearchRedisKeys.PENDING).isEqualTo("skillhub:search:index:pending");
        assertThat(RedisKeyConstants.STORAGE_DELETIONS).isEqualTo("skillhub:common:storage:deletions");
        assertThat(RedisKeyConstants.STORAGE_HOLD_PREFIX).isEqualTo("skillhub:common:storage:hold:");
        assertThat(RedisKeyConstants.LOCK_STORAGE_DELETE_PREFIX).isEqualTo("skillhub:lock:storage-delete-");
        assertThat(DraftCleanupRequestedEvent.LOCK_KEY).isEqualTo("skillhub:lock:draft-cleanup");
        assertThat(RedisKeyConstants.LOCK_SEARCH_INDEX).isEqualTo("skillhub:lock:search-index");
        assertThat(ArtifactRedisKeys.requestRate("abc123")).isEqualTo("skillhub:rate:artifact:abc123");
    }

    /** 动态业务标识的空值、冒号和空白限制与旧版本一致，不向Redis发送畸形键。 */
    @Test void artifactRateIdentifierKeepsItsValidationBoundary() {
        for (String value : Arrays.asList(null, "", " ", "a:b", "a b", "a\tb", "a\nb")) {
            assertThatThrownBy(() -> ArtifactRedisKeys.requestRate(value)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
