package com.openjiuwen.marketplace.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Git 源；凭据加密引用存储，不同步二进制内容
 * <p>对应表：git_sources</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("git_sources")
public class GitSources implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Git 源 ID，ULID（时间有序字符串） */
    @TableId(value = "git_source_id", type = IdType.ASSIGN_ID)
    private String gitSourceId;

    /** 归属人用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 源名称 */
    @TableField("name")
    private String name;

    /** 仓库地址，可含凭据：`https://user:token@host/org/repo.git`（后端回显须掩码） */
    @TableField("repo_url")
    private String repoUrl;

    /** 分支或标签 */
    @TableField("ref")
    private String ref;

    /** skills 子路径 */
    @TableField("skills_subpath")
    private String skillsSubpath;

    /** 同步资产默认可见性：public 公开 / private 私有 */
    @TableField("visibility_scope")
    private String visibilityScope;

    /** 是否启用：1 启用 / 0 停用 */
    @TableField("enabled")
    private Integer enabled;

    /** 最近同步状态：syncing 同步中 / success 成功 / partial_failure 部分失败 / failed 失败 */
    @TableField("last_index_status")
    private String lastIndexStatus;

    /** 最近同步错误 */
    @TableField("last_index_error")
    private String lastIndexError;

    /** 最近同步时间（北京时间） */
    @TableField("last_indexed_at")
    private LocalDateTime lastIndexedAt;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 最后修改人用户 ID，关联 users.user_id（归属人/管理员；后台同步为空） */
    @TableField("update_by")
    private String updateBy;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
