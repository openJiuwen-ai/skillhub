package com.openjiuwen.distribution.search.config;

import com.openjiuwen.distribution.search.index.IndexMaintenance;
import com.openjiuwen.common.redis.SearchRedisKeys;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.*;

/** Redis广播热加载只注册一个明确的topic，监听回调只唤醒有界后台任务，不在订阅线程构建索引。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class IndexReloadConfiguration {
    /** 独立容器生命周期由Spring管理，广播失败由30秒轮询Redis指针补偿。 */
    @Bean public RedisMessageListenerContainer searchIndexReloadContainer(RedisConnectionFactory connections, IndexMaintenance maintenance) {
        var container = new RedisMessageListenerContainer(); container.setConnectionFactory(connections);
        container.addMessageListener(maintenance, new ChannelTopic(SearchRedisKeys.RELOAD_TOPIC)); return container;
    }
}
