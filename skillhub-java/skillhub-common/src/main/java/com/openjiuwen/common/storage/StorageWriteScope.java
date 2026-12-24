package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** 服务端分配的一次上传命名空间，不允许从请求或数据库恢复写入权限。 */
public final class StorageWriteScope {
    private final String uploadId = UUID.randomUUID().toString();
    private final Set<String> issued = ConcurrentHashMap.newKeySet();
    private String publicationPrefix;

    /** 仅通过allocate创建新的随机命名空间，不接受调用方指定ID。 */
    private StorageWriteScope() { }

    /** 创建全新上传范围；持久化的是对象路径，而不是可重复使用的写入许可。 */
    public static StorageWriteScope allocate() { return new StorageWriteScope(); }

    /** 返回服务端随机分配的上传ID，供对象元数据、暂存和补偿关联。 */
    public String uploadId() { return uploadId; }

    /** 索引构建ID来自本次随机范围，不能由旧快照路径或客户端指定。 */
    public String indexBuildId() { return uploadId.replace("-", ""); }

    /** 分配本次构建分组数据的一次写入许可，路径仍兼容已有快照读取格式。 */
    public Target indexRecords(String group) {
        return issue(StorageKeyBuilder.indexManifestKey(group, indexBuildId()).replace("manifest.json", "records.ndjson"));
    }

    /** 分组清单及catalog同属本次构建范围，每个目标只能分配一次。 */
    public Target indexManifest(String group) { return issue(StorageKeyBuilder.indexManifestKey(group, indexBuildId())); }

    /** 分配一次暂存ZIP写入许可。 */
    public Target temporaryPackage() { return issue(StorageKeyBuilder.tempPackageKey(uploadId)); }

    /** 分配本次上传独占目录中的正式ZIP写入许可。 */
    public Target packageFile(String assetId, String version) { return issue(bind(assetId, version) + "package.zip"); }

    /** 图标与ZIP必须绑定同一资产、版本及上传目录。 */
    public Target iconFile(String assetId, String version) { return issue(bind(assetId, version) + "icon.png"); }

    /** 防止同一上传范围被错误复用到其他资产或版本。 */
    private synchronized String bind(String assetId, String version) {
        String prefix = StorageKeyBuilder.isolatedVersionPrefix(assetId, version, uploadId);
        if (publicationPrefix != null && !publicationPrefix.equals(prefix)) throw new BizException(CommonErrorCode.PARAM_INVALID, "上传范围不能绑定其他资产或版本");
        publicationPrefix = prefix; return prefix;
    }

    /** 同一路径只分配一次许可；失败重试必须重新分配上传范围。 */
    private Target issue(String key) {
        if (!issued.add(key)) throw new BizException(CommonErrorCode.VERSION_EXISTS);
        return new Target(key);
    }

    /** 不可由外部构造的一次写入许可，不提供反序列化入口。 */
    public static final class Target {
        private final String key;
        private final AtomicBoolean consumed = new AtomicBoolean();
        private Target(String key) { this.key = key; }
        /** 只读路径用于保存回执，不代表允许再次写入。 */
        public String key() { return key; }
        /** 在发出远程请求前消费许可；即使失败也不能重用目标。 */
        public String claim() {
            if (!consumed.compareAndSet(false, true)) throw new BizException(CommonErrorCode.VERSION_EXISTS);
            return key;
        }
    }
}
