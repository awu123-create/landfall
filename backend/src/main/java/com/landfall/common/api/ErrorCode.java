package com.landfall.common.api;

import org.springframework.http.HttpStatus;

/**
 * 统一业务错误码枚举（5 位分域编码，已退役错误码禁止复用；本枚举仅登记当前代码树内有真实抛出或映射方的错误码）。
 */
public enum ErrorCode {
    BAD_REQUEST(10400, HttpStatus.BAD_REQUEST, "请求参数不合法"),
    NOT_FOUND(10404, HttpStatus.NOT_FOUND, "资源不存在"),
    METHOD_NOT_ALLOWED(10405, HttpStatus.METHOD_NOT_ALLOWED, "请求方法不支持"),
    INTERNAL_ERROR(10500, HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误"),

    UNAUTHORIZED(20001, HttpStatus.UNAUTHORIZED, "请先登录"),
    FORBIDDEN(20003, HttpStatus.FORBIDDEN, "无权执行该操作"),
    ACCOUNT_BANNED(20004, HttpStatus.FORBIDDEN, "账号已被封禁"),
    SESSION_EXPIRED(20006, HttpStatus.UNAUTHORIZED, "登录会话已失效，请重新登录"),
    ADMIN_ACCESS_DENIED(20007, HttpStatus.FORBIDDEN, "无后台访问权限"),

    USERNAME_ALREADY_EXISTS(20101, HttpStatus.BAD_REQUEST, "用户名已被占用"),
    EMAIL_ALREADY_EXISTS(20102, HttpStatus.BAD_REQUEST, "邮箱已被注册"),
    INVALID_CREDENTIALS(20103, HttpStatus.BAD_REQUEST, "账号或密码错误"),
    INVALID_OLD_PASSWORD(20104, HttpStatus.BAD_REQUEST, "原密码错误"),
    ADMIN_SELF_OPERATION_FORBIDDEN(20105, HttpStatus.BAD_REQUEST, "不能对当前登录管理员账号自身执行该操作"),

    // 包 2 媒体上传专用错误码 (301xx)
    FILE_EMPTY(30101, HttpStatus.BAD_REQUEST, "上传的文件不能为空"),
    FILE_TOO_LARGE(30102, HttpStatus.BAD_REQUEST, "文件大小超出限制"),
    INVALID_FILE_EXTENSION(30103, HttpStatus.BAD_REQUEST, "不支持的文件扩展名"),
    INVALID_FILE_HEADER(30104, HttpStatus.BAD_REQUEST, "文件内容与扩展名不符（魔数校验失败）"),
    MEDIA_ASSET_NOT_FOUND(30105, HttpStatus.NOT_FOUND, "媒体素材不存在"),
    MEDIA_ASSET_NOT_OWNED(30106, HttpStatus.FORBIDDEN, "素材不属于当前用户"),
    MEDIA_ASSET_ALREADY_BOUND(30107, HttpStatus.BAD_REQUEST, "素材已绑定其他作品"),
    MEDIA_COUNT_INVALID(30108, HttpStatus.BAD_REQUEST, "素材数量不合法"),
    MEDIA_TYPE_MISMATCH(30109, HttpStatus.BAD_REQUEST, "图文与视频不能混排"),
    MEDIA_UPLOAD_INCOMPLETE(30112, HttpStatus.BAD_REQUEST, "媒体文件尚未完成对象存储直传"),
    MEDIA_UPLOAD_METADATA_MISMATCH(30113, HttpStatus.BAD_REQUEST, "对象存储文件大小或类型与上传声明不符"),
    // 跨机转码编排与签名播放列表（30114~30118）
    MEDIA_TRANSCODE_JOB_NOT_FOUND(30114, HttpStatus.NOT_FOUND, "转码任务不存在或不在处理中"),
    MEDIA_PLAYLIST_NOT_READY(30115, HttpStatus.NOT_FOUND, "视频播放列表尚未就绪"),
    MEDIA_PLAYLIST_SIGNATURE_INVALID(30116, HttpStatus.NOT_FOUND, "播放列表签名无效或已过期"),
    MEDIA_PLAYLIST_TOO_LARGE(30117, HttpStatus.BAD_REQUEST, "播放列表索引文本超过大小上限"),
    MEDIA_WORKER_UNAUTHORIZED(30118, HttpStatus.FORBIDDEN, "转码任务接口调用凭据无效"),

    // 包 2 标签写入限制 (302xx；30204 标签重命名重名已随后台改标签名下线退役，禁止复用)
    TAG_COUNT_EXCEEDED(30201, HttpStatus.BAD_REQUEST, "标签数量超过上限"),
    TAG_TOO_LONG(30202, HttpStatus.BAD_REQUEST, "单个标签长度超过上限"),
    TAG_NOT_FOUND(30203, HttpStatus.NOT_FOUND, "标签不存在"),

    // 包 3 作品读取与包 7 同步敏感词拦截 (300xx)
    POST_NOT_FOUND(30001, HttpStatus.NOT_FOUND, "作品不存在或无权查看"),
    SENSITIVE_WORD_DETECTED(30004, HttpStatus.BAD_REQUEST, "内容包含敏感词"),

    // 包 4 评分与评论 (400xx)
    CANNOT_RATE_OWN_POST(40001, HttpStatus.BAD_REQUEST, "不能给自己的作品评分"),
    RATING_OUT_OF_RANGE(40002, HttpStatus.BAD_REQUEST, "评分必须在 1~5 之间"),
    COMMENT_PARENT_NOT_FOUND(40003, HttpStatus.BAD_REQUEST, "父评论不存在或不属于该作品"),
    CANNOT_REPORT_OWN_COMMENT(40004, HttpStatus.BAD_REQUEST, "不能举报自己的评论"),

    // 包 5 社交与关注 (500xx)
    CANNOT_FOLLOW_SELF(50001, HttpStatus.BAD_REQUEST, "不能关注自己"),
    USER_NOT_FOUND(50002, HttpStatus.NOT_FOUND, "目标用户不存在"),

    // 包 7 大模型创作助手与总结 (600xx)
    AI_QUOTA_EXCEEDED(60001, HttpStatus.TOO_MANY_REQUESTS, "今日 AI 助手调用次数已达上限"),
    AI_SERVICE_UNAVAILABLE(60002, HttpStatus.SERVICE_UNAVAILABLE, "AI 服务暂不可用，请稍后再试"),

    // 包 1 后台 RBAC 角色与权限树 (700xx)
    BUILTIN_ROLE_DELETE_FORBIDDEN(70001, HttpStatus.BAD_REQUEST, "内置角色不可删除"),
    ROLE_NOT_FOUND(70002, HttpStatus.NOT_FOUND, "角色不存在"),
    ROLE_CODE_ALREADY_EXISTS(70003, HttpStatus.BAD_REQUEST, "角色编码已存在"),
    INVALID_PERMISSION_IDS(70004, HttpStatus.BAD_REQUEST, "存在无效的权限点"),
    ADMIN_CORE_PERMISSION_REQUIRED(70005, HttpStatus.BAD_REQUEST, "超级管理员不可移除核心后台权限"),

    // 包 7 敏感词库与内容审核治理 (701xx)
    SENSITIVE_WORD_ALREADY_EXISTS(70101, HttpStatus.BAD_REQUEST, "敏感词已存在"),
    SENSITIVE_WORD_NOT_FOUND(70102, HttpStatus.NOT_FOUND, "敏感词不存在");

    private final int code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int code() {
        return code;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    public String resolveMessage(String customMessage) {
        return (customMessage == null || customMessage.isBlank()) ? defaultMessage : customMessage;
    }
}
