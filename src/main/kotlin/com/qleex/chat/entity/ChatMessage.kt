package com.qleex.chat.entity

import com.qleex.chat.enums.ChatMessageType
import com.qleex.chat.enums.ChatMessageVisibility
import com.qleex.chat.enums.ChatSystemAction
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "chat_messages")
class ChatMessage(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "thread_id", nullable = false)
    val thread: BookingChatThread,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sender_id", nullable = false)
    val sender: User,

    @Column(name = "client_message_id")
    val clientMessageId: UUID? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "message_type", nullable = false)
    val messageType: ChatMessageType = ChatMessageType.TEXT,

    @Enumerated(EnumType.STRING)
    @Column(name = "visibility", nullable = false)
    val visibility: ChatMessageVisibility = ChatMessageVisibility.ALL,

    @Column(nullable = false)
    val message: String,

    // Photo attachment (messageType = IMAGE). The key is an S3 object under chat/original/{userId}/…;
    // the public URL is built in the DTO layer via StorageService.getPublicUrl.
    @Column(name = "attachment_object_key")
    val attachmentObjectKey: String? = null,

    @Column(name = "attachment_content_type")
    val attachmentContentType: String? = null,

    @Column(name = "attachment_width")
    val attachmentWidth: Int? = null,

    @Column(name = "attachment_height")
    val attachmentHeight: Int? = null,

    // C2: inline-action discriminator for SYSTEM auto-cards (review / rebook). NULL otherwise.
    @Enumerated(EnumType.STRING)
    @Column(name = "system_action")
    val systemAction: ChatSystemAction? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
