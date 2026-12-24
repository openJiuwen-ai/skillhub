package com.openjiuwen.distribution.search.index;

import com.openjiuwen.common.error.BizException;
import net.javacrumbs.shedlock.core.*;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 锁冲突及续租失败必须停止写入，不能把依赖故障当作允许无锁构建。 */
class IndexBuildLockTest {
    @Test @DisplayName("被占用的锁立即拒绝，失去续租后也拒绝继续构建")
    void rejectsConflictAndLostLease() {
        assertThatThrownBy(() -> new IndexBuildLock(config -> Optional.empty()).acquire()).isInstanceOf(BizException.class);
        var held = mock(SimpleLock.class); given(held.extend(any(Duration.class), any(Duration.class))).willReturn(Optional.empty());
        try (var lease = new IndexBuildLock(config -> Optional.of(held)).acquire()) {
            assertThatThrownBy(lease::check).isInstanceOf(BizException.class);
        }
        then(held).should().unlock();
    }
}
