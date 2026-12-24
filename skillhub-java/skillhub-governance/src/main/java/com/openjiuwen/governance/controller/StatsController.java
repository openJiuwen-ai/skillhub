package com.openjiuwen.governance.controller;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.governance.dto.StatsOverviewResponse;
import com.openjiuwen.governance.dto.StatsTopResponse;
import com.openjiuwen.governance.dto.StatsTrendResponse;
import com.openjiuwen.governance.service.StatsExportService;
import com.openjiuwen.governance.service.StatsQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 管理端审计与运营统计接口。
 *
 * <p>仅具备 {@code stats.view} 权限的审核员/系统管理员可访问。提供全量概览、时间趋势、
 * 资产/群组/密钥 Top 排行和 CSV 导出；导出会写 {@code stats.export} 审计。
 */
@RestController
@RequestMapping("/stats")
@RequirePermission(RolePermissions.STATS_VIEW)
public class StatsController {

    /** 导出文件名时间格式 */
    private static final DateTimeFormatter FILE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final StatsQueryService statsQueryService;

    private final StatsExportService statsExportService;

    /**
     * 构造统计 Controller。
     *
     * @param statsQueryService  统计查询服务
     * @param statsExportService 统计导出服务
     */
    public StatsController(StatsQueryService statsQueryService, StatsExportService statsExportService) {
        this.statsQueryService = statsQueryService;
        this.statsExportService = statsExportService;
    }

    /**
     * 查询全量统计概览。
     *
     * @return 统计概览
     */
    @GetMapping("/overview")
    public Result<StatsOverviewResponse> overview() {
        return Result.success(statsQueryService.getOverview());
    }

    /**
     * 查询统计趋势。
     *
     * @param range     范围：7d / 30d / 90d / custom；为空默认 7d
     * @param from      自定义开始日期
     * @param to        自定义结束日期
     * @param startTime from 的兼容别名
     * @param endTime   to 的兼容别名
     * @return 趋势数据
     */
    @GetMapping("/trend")
    public Result<StatsTrendResponse> trend(
            @RequestParam(value = "range", required = false) String range,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "startTime", required = false) String startTime,
            @RequestParam(value = "endTime", required = false) String endTime) {
        return Result.success(statsQueryService.getTrend(range, firstNonBlank(from, startTime),
                firstNonBlank(to, endTime)));
    }

    /**
     * 查询统计 Top 排行。
     *
     * @param dimension 维度：asset / group / key；为空默认 asset
     * @param limit     返回条数，默认 10、最大 50
     * @param range     范围：7d / 30d / 90d / custom / all；为空表示全部时间
     * @param from      自定义开始日期
     * @param to        自定义结束日期
     * @param startTime from 的兼容别名
     * @param endTime   to 的兼容别名
     * @return Top 排行
     */
    @GetMapping("/top")
    public Result<StatsTopResponse> top(
            @RequestParam(value = "dimension", required = false) String dimension,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "range", required = false) String range,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "startTime", required = false) String startTime,
            @RequestParam(value = "endTime", required = false) String endTime) {
        return Result.success(statsQueryService.getTop(dimension, limit, range, firstNonBlank(from, startTime),
                firstNonBlank(to, endTime)));
    }

    /**
     * 导出统计 CSV。
     *
     * @param range     范围：7d / 30d / 90d / custom；为空默认 7d
     * @param from      自定义开始日期
     * @param to        自定义结束日期
     * @param startTime from 的兼容别名
     * @param endTime   to 的兼容别名
     * @param limit     Top 条数，默认 10、最大 50
     * @param request   HTTP 请求
     * @return CSV 文件响应
     */
    @GetMapping(value = "/export", produces = "text/csv")
    public ResponseEntity<byte[]> export(
            @RequestParam(value = "range", required = false) String range,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "startTime", required = false) String startTime,
            @RequestParam(value = "endTime", required = false) String endTime,
            @RequestParam(value = "limit", required = false) Integer limit,
            HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        byte[] csv = statsExportService.exportCsv(range, firstNonBlank(from, startTime),
                firstNonBlank(to, endTime), limit, principal);
        String fileName = "stats_" + LocalDateTime.now(TimeConstants.ZONE).format(FILE_TIME_FORMATTER) + ".csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"");
        return new ResponseEntity<>(csv, headers, HttpStatus.OK);
    }

    /**
     * 返回第一个非空白值。
     *
     * @param first  优先值
     * @param second 备用值
     * @return 非空白值；均为空返回 null
     */
    private String firstNonBlank(String first, String second) {
        if (StringUtils.hasText(first)) {
            return first;
        }
        if (StringUtils.hasText(second)) {
            return second;
        }
        return null;
    }
}
