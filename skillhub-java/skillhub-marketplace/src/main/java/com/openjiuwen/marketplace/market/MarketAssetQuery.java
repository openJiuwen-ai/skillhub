package com.openjiuwen.marketplace.market;

import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.data.query.MarketAssetCriteria;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import java.util.*;

/** 资产列表参数：published匿名市场、draft本人草稿、deprecated管理列表；身份不由参数指定。 */
@Getter
@Setter
public class MarketAssetQuery {
    /** 省略为published；draft仅本人，deprecated限作者/系统管理员，offline不开放。 */
    @NotNull
    private Lifecycle lifecycle = Lifecycle.PUBLISHED;
    /** 分类ID，未传表示全部分类。 */
    @Size(min = 1, max = 50) @Pattern(regexp = "\\S+")
    private String categoryId;
    /** 发布者显示名，完整名称匹配users.name；同名可匹配多人，不用作登录身份或草稿归属。 */
    @Size(max = 128)
    private String publisherName;
    /** 六类资产类型编码，按公共枚举转换器绑定。 */
    private AssetType assetType;
    /** 完整标签AND匹配，大小写敏感；标签不能包含作为存储分隔符的逗号或控制字符。 */
    @Size(max = 20)
    private List<@NotBlank @Size(max = 64) @Pattern(regexp = "[^,，\\p{Cntrl}]+") String> tags = List.of();
    /** 纯空白按无关键词处理，其余正文交给现有召回契约。 */
    @Size(max = 512)
    private String keyword;
    /** 草稿及废弃资产固定latest；正常资产无关键词latest、有关键词relevance。 */
    private MarketSort sort;
    /** 从1开始，非法非正值按公共分页规范归一化。 */
    private Long pageNum;
    /** 默认10，最大100，复用公共分页上限。 */
    private Long pageSize;

    /** 去除关键词首尾空白，空串不触发embedding调用。 */
    public String normalizedKeyword() { return keyword == null || keyword.isBlank() ? null : keyword.strip(); }

    /** 去除名称首尾空白，空白视为未筛选；不将名称转换为可信用户身份。 */
    public String normalizedPublisherName() {
        return publisherName == null || publisherName.isBlank() ? null : publisherName.strip();
    }

    /** 标识本人草稿分支，入口必须另外校验真实登录用户。 */
    public boolean isDraft() { return lifecycle == Lifecycle.DRAFT; }

    /** 废弃资产不进入公开检索，由登录用户管理范围限定。 */
    public boolean isDeprecated() { return lifecycle == Lifecycle.DEPRECATED; }

    /** 校验生命周期、排序白名单及分页边界，草稿关键词不进入公开检索。 */
    public void validateMode() {
        if (lifecycle != Lifecycle.DRAFT && lifecycle != Lifecycle.PUBLISHED && lifecycle != Lifecycle.DEPRECATED) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "lifecycle仅支持draft、published或deprecated");
        }
        MarketSort expected = isDraft() || isDeprecated() || normalizedKeyword() == null ? MarketSort.LATEST : MarketSort.RELEVANCE;
        if (sort != null && sort != expected) throw new BizException(CommonErrorCode.PARAM_INVALID,
                "草稿及废弃资产使用latest；正常资产无关键词使用latest，有关键词使用relevance");
        try { Math.multiplyExact(normalizedPageNum() - 1, normalizedPageSize()); }
        catch (ArithmeticException ex) { throw new BizException(CommonErrorCode.PARAM_INVALID, "分页偏移超过支持范围"); }
    }

    /** 分页页码使用公共归一化规则。 */
    public long normalizedPageNum() { return PaginationConstants.normalizePageNum(pageNum); }
    /** 每页数量使用公共归一化规则，不在本模块另设分页上限。 */
    public long normalizedPageSize() { return PaginationConstants.normalizePageSize(pageSize); }

    /** 名称筛选始终回表生效；普通/降级查询包含LIKE，语义召回不再用LIKE误过滤同义结果。 */
    public MarketAssetCriteria criteria(boolean includeKeyword) {
        var patterns = (tags == null ? List.<String>of() : tags).stream().map(String::strip).distinct()
                .map(tag -> "(?:^|[,，])\\s*" + regexLiteral(tag) + "\\s*(?:[,，]|$)").toList();
        String text = includeKeyword ? normalizedKeyword() : null;
        String literal = text == null ? null : "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        return new MarketAssetCriteria(categoryId, assetType == null ? null : assetType.getCode(), patterns, literal,
                normalizedPublisherName());
    }

    /** 逐个转义正则元字符，兼容MySQL ICU及测试引擎；不使用Java专有的嵌套\\Q/\\E引用拼接。 */
    private String regexLiteral(String tag) {
        var escaped = new StringBuilder();
        for (char value : tag.toCharArray()) {
            if ("\\.^$|?*+()[]{}".indexOf(value) >= 0) escaped.append('\\');
            escaped.append(value);
        }
        return escaped.toString();
    }
}
