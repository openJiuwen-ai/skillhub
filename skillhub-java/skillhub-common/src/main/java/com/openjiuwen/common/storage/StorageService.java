package com.openjiuwen.common.storage;

import java.io.InputStream;
import java.net.URI;
import java.util.Map;

/** 私有对象存储契约。调用方负责业务鉴权和输入流关闭，返回的读取流也必须关闭。 */
public interface StorageService {

    /**
     * 仅在对象不存在时上传，禁止覆盖，冲突返回 VERSION_EXISTS。
     * @param key 桶内相对路径
     * @param input 文件流，方法不会主动关闭
     * @param size 精确字节数
     * @param contentType MIME 类型
     * @param metadata 自定义元数据，不允许包含凭证
     */
    void upload(String key, InputStream input, long size, String contentType, Map<String, String> metadata);

    /**
     * 写入服务端新分配的一次目标，兼容不支持条件创建的MinIO。
     * 只允许全新命名空间；目标许可在发请求前消费，不得通过已知路径恢复或重试覆盖。
     * 资产版本唯一性由所属业务模块的数据库唯一约束保证。
     */
    void uploadFresh(StorageWriteScope.Target target, InputStream input, long size, String contentType, Map<String, String> metadata);

    /** 将已校验暂存内容写入全新目标，读取流在本方法关闭。 */
    default void copyFresh(String sourceKey, StorageWriteScope.Target target, Map<String, String> metadata) {
        var source = metadata(sourceKey);
        try (var input = open(sourceKey, null)) {
            uploadFresh(target, input, source.size(), source.contentType(), metadata);
        } catch (java.io.IOException failure) {
            throw new com.openjiuwen.common.error.BizException(com.openjiuwen.common.error.CommonErrorCode.SERVICE_UNAVAILABLE, "对象流关闭失败");
        }
    }

    /** 获取对象元数据，不存在返回 NOT_FOUND，服务故障返回 SERVICE_UNAVAILABLE。 */
    StorageMetadata metadata(String key);

    /** 判断对象存在性，仅对象不存在返回 false，依赖故障仍抛异常。 */
    boolean exists(String key);

    /** 读取对象；range 可为空或合法的单段 HTTP Range，调用方必须关闭返回流。 */
    InputStream open(String key, String range);

    /** 幂等删除对象，业务方必须在数据库提交后调用。 */
    void delete(String key);

    /** 流式复制到不存在的目标，禁止覆盖已有目标。 */
    void copy(String sourceKey, String targetKey, Map<String, String> metadata);

    /** 生成最长五分钟的临时下载链接；不得缓存或记录完整链接。 */
    URI presign(String key, String downloadName);

    /** 按前缀分页列举对象，供补偿及 GC 对账使用，游标可为空。 */
    StoragePage list(String prefix, String cursor);
}
