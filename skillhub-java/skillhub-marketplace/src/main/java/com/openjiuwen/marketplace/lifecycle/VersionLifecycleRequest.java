package com.openjiuwen.marketplace.lifecycle;

import jakarta.validation.constraints.*;

/**
 * 单版本下架/恢复请求，不接受发布结果、审核状态、操作者或角色作为可信输入。
 * @param versionId 目标版本ID，所属资产由服务端反查
 * @param status offline下架，published恢复
 */
public record VersionLifecycleRequest(@NotBlank @Size(max = 50) String versionId,
                                      @NotNull VersionLifecycleStatus status) { }
