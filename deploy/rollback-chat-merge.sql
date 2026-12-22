-- V15가 합친 챗봇 대화를 합치기 전 대화로 다시 나눈다. 평소 되돌리기에는 필요 없다(이전 이미지는 합친 대화로도 동작한다).
-- 쓰는 때와 순서는 docs/schema-migration-plan.md "V14, V15". 백엔드를 멈추고 백업한 뒤 실행하고, 이전 이미지로 띄운다.
-- 합친 뒤에 물은 질문은 남아 있던 대화에 그대로 둔다. 마지막 질문에서 30일이 지났거나 지운 대화는 기록이 없어 나누지 않는다.
START TRANSACTION;

UPDATE chat_conversations SET scope_trip_id = NULL WHERE scope_trip_id IS NOT NULL;

INSERT INTO chat_conversations (id, user_id, trip_id, title, created_at, last_message_at)
SELECT b.conversation_id, b.user_id, b.trip_id, b.title, b.created_at, b.last_message_at
FROM chat_merge_conversations b
WHERE b.merged_into_id <> b.conversation_id;

UPDATE chat_turns t
JOIN chat_merge_turns m ON m.turn_id = t.id
SET t.conversation_id = m.conversation_id;

UPDATE chat_conversations c
JOIN chat_merge_conversations b ON b.conversation_id = c.id AND b.merged_into_id = c.id
SET c.title = b.title, c.created_at = b.created_at;

DELETE FROM chat_merge_conversations;

COMMIT;
