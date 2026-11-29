package com.group3.mcrescue.backend;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * One real-time chat message between a rescuer and a rider.
 *
 * <p>Shape mirrors the Android {@code Message} DTO with the extra fields the
 * live sheet needs (senderRole, sentAt / message aliases). Broadcast on
 * {@code /topic/rescue.{requestId}.chat}.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatMessage {

    private String messageId = "";
    private String requestId = "";
    private String senderId = "";
    private String senderName = "";
    private String senderRole = "RIDER";
    private String message = "";
    private String text = "";
    private String deliveryState = "SENT";
    private long sentAt = 0L;
    private long createdAt = 0L;

    public ChatMessage() {
    }

    /** Normalises aliases so every consumer sees the same values. */
    public void normalise() {
        if (messageId == null || messageId.isEmpty()) {
            messageId = "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        if (message == null || message.isEmpty()) message = text;
        if (text == null || text.isEmpty()) text = message;
        long now = System.currentTimeMillis();
        if (sentAt <= 0) sentAt = createdAt > 0 ? createdAt : now;
        if (createdAt <= 0) createdAt = sentAt;
        if (senderRole == null || senderRole.isEmpty()) senderRole = "RIDER";
    }

    public String getMessageId() { return messageId; }
    public void setMessageId(String messageId) { this.messageId = messageId; }

    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }

    public String getSenderId() { return senderId; }
    public void setSenderId(String senderId) { this.senderId = senderId; }

    public String getSenderName() { return senderName; }
    public void setSenderName(String senderName) { this.senderName = senderName; }

    public String getSenderRole() { return senderRole; }
    public void setSenderRole(String senderRole) { this.senderRole = senderRole; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public String getText() { return text; }
    public void setText(String text) { this.text = text; }

    public String getDeliveryState() { return deliveryState; }
    public void setDeliveryState(String deliveryState) { this.deliveryState = deliveryState; }

    public long getSentAt() { return sentAt; }
    public void setSentAt(long sentAt) { this.sentAt = sentAt; }

    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
