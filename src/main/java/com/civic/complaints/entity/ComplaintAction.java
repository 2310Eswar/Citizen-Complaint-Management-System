package com.civic.complaints.entity;

/**
 * Authoritative action capabilities returned on complaint DTOs for UI gating.
 * Server endpoints always re-validate transitions and permissions independently.
 */
public enum ComplaintAction {
    ASSIGN,
    REASSIGN,
    ACCEPT,
    ADD_INTERNAL_NOTE,
    FLAG_NEEDS_INFO,
    COMPLETE_WORK,
    FORWARD_TO_HEAD,
    UPLOAD_AFTER_PHOTO,
    SEND_INFO_REQUEST,
    PUBLISH_UPDATE,
    APPROVE_RESOLUTION,
    RETURN_FOR_REWORK,
    REJECT,
    REPLY_TO_INFO_REQUEST,
    COMMENT
}
