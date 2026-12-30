package dev.mirka.figura_avatar_sync;

import java.util.List;

/** Translation keys stored in assets/figura_avatar_sync/lang/{en_us,ru_ru}.json. */
public final class Messages {
    public static final String BLOCK_TITLE = "figura_avatar_sync.message.block_title";
    public static final String BLOCK_BODY = "figura_avatar_sync.message.block_body";
    public static final String BLOCK_CONTINUE = "figura_avatar_sync.message.block_continue";
    public static final String PREVIEW_FAILED = "figura_avatar_sync.message.preview_failed";
    public static final String SELECTION_WITHDREW = "figura_avatar_sync.message.selection_withdrew";
    public static final String RELAY_ACTIVE = "figura_avatar_sync.message.relay_active";
    public static final String PUBLISHED = "figura_avatar_sync.message.published";
    public static final String RELAY_DISABLED = "figura_avatar_sync.message.relay_disabled";
    public static final String SELECT_AVATAR = "figura_avatar_sync.message.select_avatar";
    public static final String UPLOAD_IN_PROGRESS = "figura_avatar_sync.message.upload_in_progress";
    public static final String INVALID_AVATAR = "figura_avatar_sync.message.invalid_avatar";
    public static final String PUBLISH_ERROR = "figura_avatar_sync.message.publish_error";
    public static final String REMOVED = "figura_avatar_sync.message.removed";
    public static final String FAIL_FORMAT = "figura_avatar_sync.message.failed.format";
    public static final String FAIL_RATE = "figura_avatar_sync.message.failed.rate";
    public static final String FAIL_SIZE = "figura_avatar_sync.message.failed.size";
    public static final String FAIL_PENDING = "figura_avatar_sync.message.failed.pending";
    public static final String FAIL_MEMORY = "figura_avatar_sync.message.failed.memory";
    public static final String FAIL_TIMEOUT = "figura_avatar_sync.message.failed.timeout";
    public static final String FAIL_UNKNOWN = "figura_avatar_sync.message.failed.unknown";
    public static final String TOOLTIP_UPLOAD = "figura_avatar_sync.tooltip.upload";
    public static final String TOOLTIP_RELOAD_SERVER = "figura_avatar_sync.tooltip.reload_server";
    public static final String TOOLTIP_DELETE = "figura_avatar_sync.tooltip.delete";
    public static final String TOOLTIP_CLOUD_UPLOAD = "figura_avatar_sync.tooltip.cloud_upload";
    public static final String TOOLTIP_CLOUD_RELOAD = "figura_avatar_sync.tooltip.cloud_reload";
    public static final String TOOLTIP_CLOUD_DELETE = "figura_avatar_sync.tooltip.cloud_delete";
    public static final String TOOLTIP_UPLOAD_IN_PROGRESS = "figura_avatar_sync.tooltip.upload_in_progress";
    public static final String TOOLTIP_UPLOAD_NO_AVATAR = "figura_avatar_sync.tooltip.upload_no_avatar";
    public static final String TOOLTIP_UPLOAD_LOADING = "figura_avatar_sync.tooltip.upload_loading";
    public static final String TOOLTIP_UPLOAD_ERROR = "figura_avatar_sync.tooltip.upload_error";
    public static final String TOOLTIP_DELETE_NONE = "figura_avatar_sync.tooltip.delete_none";
    public static final String STATUS_RELAY_CONNECTED = "figura_avatar_sync.status.relay_connected";
    public static final String ADMIN_DELETE_STORED = "figura_avatar_sync.admin.delete_stored";
    public static final String ADMIN_STORED_INFO = "figura_avatar_sync.admin.stored_info";
    public static final String ADMIN_MENU = "figura_avatar_sync.admin.menu";
    public static final String ADMIN_DELETE_CONFIRM = "figura_avatar_sync.admin.delete_confirm";
    public static final String ADMIN_RESEND = "figura_avatar_sync.admin.resend";
    public static final String ADMIN_RESEND_SHORT = "figura_avatar_sync.admin.resend_short";
    public static final String ADMIN_DELETE_SHORT = "figura_avatar_sync.admin.delete_short";
    public static final String ADMIN_EMPTY = "figura_avatar_sync.admin.empty";
    public static final String ADMIN_LOADING = "figura_avatar_sync.admin.loading";
    public static final String ADMIN_REFRESH = "figura_avatar_sync.admin.refresh";
    public static final String ADMIN_RESEND_ALL = "figura_avatar_sync.admin.resend_all";
    public static final String ADMIN_CLEAR_ALL = "figura_avatar_sync.admin.clear_all";
    public static final String ADMIN_CLEAR_CONFIRM = "figura_avatar_sync.admin.clear_confirm";
    public static final String ADMIN_SORT_NAME = "figura_avatar_sync.admin.sort_name";
    public static final String ADMIN_SORT_SIZE = "figura_avatar_sync.admin.sort_size";
    public static final String ADMIN_BLOCK = "figura_avatar_sync.admin.block";
    public static final String ADMIN_UNBLOCK = "figura_avatar_sync.admin.unblock";
    public static final String ADMIN_BLOCK_SHORT = "figura_avatar_sync.admin.block_short";
    public static final String ADMIN_UNBLOCK_SHORT = "figura_avatar_sync.admin.unblock_short";
    public static final String ADMIN_VIEW = "figura_avatar_sync.admin.view";
    public static final String ADMIN_BLOCKED_STATE = "figura_avatar_sync.admin.blocked_state";
    public static final String ADMIN_ONLINE = "figura_avatar_sync.admin.online";
    public static final String ADMIN_OFFLINE = "figura_avatar_sync.admin.offline";

    public static final List<String> ALL = List.of(
            BLOCK_TITLE, BLOCK_BODY, BLOCK_CONTINUE, PREVIEW_FAILED,
            SELECTION_WITHDREW, RELAY_ACTIVE, PUBLISHED, RELAY_DISABLED, SELECT_AVATAR,
            UPLOAD_IN_PROGRESS, INVALID_AVATAR, PUBLISH_ERROR, REMOVED,
            FAIL_FORMAT, FAIL_RATE, FAIL_SIZE, FAIL_PENDING, FAIL_MEMORY, FAIL_TIMEOUT, FAIL_UNKNOWN,
            TOOLTIP_UPLOAD, TOOLTIP_RELOAD_SERVER, TOOLTIP_DELETE, TOOLTIP_CLOUD_UPLOAD, TOOLTIP_CLOUD_RELOAD, TOOLTIP_CLOUD_DELETE,
            TOOLTIP_UPLOAD_IN_PROGRESS, TOOLTIP_UPLOAD_NO_AVATAR, TOOLTIP_UPLOAD_LOADING,
            TOOLTIP_UPLOAD_ERROR, TOOLTIP_DELETE_NONE, STATUS_RELAY_CONNECTED,
            ADMIN_DELETE_STORED, ADMIN_STORED_INFO, ADMIN_MENU, ADMIN_DELETE_CONFIRM,
            ADMIN_RESEND, ADMIN_RESEND_SHORT, ADMIN_DELETE_SHORT, ADMIN_EMPTY, ADMIN_LOADING,
            ADMIN_REFRESH, ADMIN_RESEND_ALL, ADMIN_CLEAR_ALL, ADMIN_CLEAR_CONFIRM,
            ADMIN_SORT_NAME, ADMIN_SORT_SIZE, ADMIN_BLOCK, ADMIN_UNBLOCK, ADMIN_BLOCK_SHORT, ADMIN_UNBLOCK_SHORT,
            ADMIN_VIEW, ADMIN_BLOCKED_STATE, ADMIN_ONLINE, ADMIN_OFFLINE);

    private Messages() {}
}
