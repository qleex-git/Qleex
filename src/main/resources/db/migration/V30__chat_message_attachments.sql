-- M6 — photo attachments in chat. Clients send reference/inspo photos, masters send results.
-- Objects live in S3 under chat/original/{userId}/… (presigned via UploadController purpose=chat).

ALTER TABLE public.chat_messages
    ADD COLUMN attachment_object_key   text,
    ADD COLUMN attachment_content_type text,
    ADD COLUMN attachment_width        integer,
    ADD COLUMN attachment_height       integer;

-- Allow the IMAGE message type.
ALTER TABLE public.chat_messages DROP CONSTRAINT chat_messages_message_type_check;
ALTER TABLE public.chat_messages
    ADD CONSTRAINT chat_messages_message_type_check
        CHECK (message_type = ANY (ARRAY['TEXT'::text, 'SYSTEM'::text, 'IMAGE'::text]));

-- An IMAGE message may have an empty caption; TEXT/SYSTEM still require non-empty body.
ALTER TABLE public.chat_messages DROP CONSTRAINT chat_messages_message_check;
ALTER TABLE public.chat_messages
    ADD CONSTRAINT chat_messages_message_check
        CHECK (length(message) <= 1000 AND (message_type = 'IMAGE'::text OR length(message) >= 1));
