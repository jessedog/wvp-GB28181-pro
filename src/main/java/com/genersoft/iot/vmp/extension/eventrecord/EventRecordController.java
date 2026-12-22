package com.genersoft.iot.vmp.extension.eventrecord;

import com.genersoft.iot.vmp.conf.exception.ControllerException;
import com.genersoft.iot.vmp.conf.security.JwtUtils;
import com.genersoft.iot.vmp.conf.security.SecurityUtils;
import com.genersoft.iot.vmp.conf.security.dto.LoginUser;
import com.genersoft.iot.vmp.vmanager.bean.ErrorCode;
import com.genersoft.iot.vmp.vmanager.bean.WVPResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.genersoft.iot.vmp.extension.eventrecord.IEventRecordService.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/event/record")
@Tag(name = "事件录像")
@SecurityRequirement(name = JwtUtils.HEADER)
@ConditionalOnProperty(name = "event-record.enabled", havingValue = "true")
public class EventRecordController {
    private final IEventRecordService service;
    private final EventRecordProperties properties;

    /** 创建和查询都从 WVP 登录上下文取所有者，禁止客户端指定其他用户。 */
    private int owner() {
        LoginUser user = SecurityUtils.getUserInfo();
        if (user == null) {
            throw new ControllerException(ErrorCode.ERROR401);
        }
        if (!properties.getUserIds().contains(user.getId())) {
            log.warn("[事件录像] 用户未授权, userId={}", user.getId());
            throw new ControllerException(ErrorCode.ERROR403);
        }
        return user.getId();
    }

    @GetMapping("/defaults")
    @Operation(summary = "读取当前手动截取的默认前后录时长")
    public WindowDefaults defaults() {
        owner();
        return new WindowDefaults(properties.getPreSeconds(), properties.getPostSeconds());
    }

    @PostMapping
    @Operation(summary = "对已有实时流提交事件录像，同一用户、通道和事件 ID 幂等")
    public Content create(@RequestBody Request request) {
        return service.create(owner(), request);
    }

    @GetMapping("/{recordId}")
    @Operation(summary = "查询我的事件录像状态")
    public Content get(@Parameter(description = "事件录像 ID") @PathVariable String recordId) {
        return service.get(owner(), recordId);
    }

    @GetMapping
    @Operation(summary = "按时间倒序列出我的事件录像")
    public List<Content> list(@Parameter(description = "通道数据库主键") @RequestParam(required = false) Integer channelId,
                              @Parameter(description = "业务事件 ID") @RequestParam(required = false) String eventId,
                              @Parameter(description = "页码") @RequestParam(defaultValue = "1") int page,
                              @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int count) {
        return service.list(owner(), channelId, eventId, page, count);
    }

    @GetMapping("/{recordId}/play")
    @Operation(summary = "读取已核验的 MP4，支持单个字节区间")
    public void play(@Parameter(description = "事件录像 ID") @PathVariable String recordId,
                     @RequestHeader(value = "Range", required = false) String range, HttpServletResponse response) {
        service.play(owner(), recordId, range, response);
    }

    @ExceptionHandler(DataAccessException.class)
    public WVPResult<Void> databaseError(DataAccessException e) {
        // SQL 异常可能携带入参和文件路径，只记录异常类型。
        log.error("[事件录像] 数据库访问失败, error={}", e.getMostSpecificCause().getClass().getSimpleName());
        return WVPResult.fail(500, "事件录像存储不可用");
    }
}
