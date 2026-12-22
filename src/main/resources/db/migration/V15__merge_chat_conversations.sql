-- 같은 사용자, 같은 여행(또는 "여행 없음")의 대화를 하나로 합친다(결정 D43). DML만 있어 실패하면 전체가 되돌아간다.
-- 가장 최근에 쓴 대화를 남기고 제목과 만든 시각은 가장 오래된 대화의 값을 쓴다. 질문은 created_at, id 순서 그대로 이어진다.
-- 건드리지 않는 것: 이미 삭제된 여행의 대화, 30일(ssafy.chat.retention-days)이 지난 대화. 둘 다 정기 정리가 지운다.
-- 여러 번 실행할 수 있다. 이전 이미지로 되돌렸다가 다시 배포할 때는 이 내용을 새 버전 파일로 한 번 더 넣는다.
-- 되돌리기: 보통은 이전 이미지로 되돌리기만 한다. 대화를 다시 나눠야 하면 deploy/rollback-chat-merge.sql.
UPDATE chat_conversations SET scope_trip_id = NULL WHERE scope_trip_id IS NOT NULL;

INSERT INTO chat_merge_conversations
    (conversation_id, user_id, trip_id, title, created_at, last_message_at, merged_into_id)
SELECT g.id, g.user_id, g.trip_id, g.title, g.created_at, g.last_message_at, g.target_id
FROM (
    SELECT c.id, c.user_id, c.trip_id, c.title, c.created_at, c.last_message_at,
           FIRST_VALUE(c.id) OVER (
               PARTITION BY c.user_id, c.trip_id ORDER BY c.last_message_at DESC, c.id DESC) AS target_id,
           COUNT(*) OVER (PARTITION BY c.user_id, c.trip_id) AS group_size
    FROM chat_conversations c
    LEFT JOIN trips t ON t.id = c.trip_id AND t.deleted_at IS NULL
    WHERE c.last_message_at > UTC_TIMESTAMP(3) - INTERVAL 30 DAY
      AND (c.trip_id IS NULL OR t.id IS NOT NULL)
) g
WHERE g.group_size > 1
ON DUPLICATE KEY UPDATE merged_into_id = g.target_id;

-- 다시 실행한 경우: 전에 합쳐 남긴 대화가 이번에 다른 대화로 합쳐지면 그 기록도 새 대화를 가리키게 한다.
UPDATE chat_merge_conversations b
JOIN chat_merge_conversations target ON target.conversation_id = b.merged_into_id
SET b.merged_into_id = target.merged_into_id
WHERE target.merged_into_id <> target.conversation_id;

INSERT IGNORE INTO chat_merge_turns (turn_id, conversation_id)
SELECT t.id, t.conversation_id
FROM chat_turns t
JOIN chat_merge_conversations b ON b.conversation_id = t.conversation_id;

UPDATE chat_conversations c
JOIN (
    SELECT b.merged_into_id, s.title, s.created_at,
           ROW_NUMBER() OVER (PARTITION BY b.merged_into_id ORDER BY s.created_at, s.id) AS position
    FROM chat_merge_conversations b
    JOIN chat_conversations s ON s.id = b.conversation_id
) oldest ON oldest.merged_into_id = c.id AND oldest.position = 1
SET c.title = oldest.title, c.created_at = oldest.created_at;

-- 대화를 지우면 질문이 함께 지워지므로(ON DELETE CASCADE) 질문을 먼저 옮긴다.
UPDATE chat_turns t
JOIN chat_merge_conversations b ON b.conversation_id = t.conversation_id
SET t.conversation_id = b.merged_into_id
WHERE b.merged_into_id <> b.conversation_id;

DELETE c
FROM chat_conversations c
JOIN chat_merge_conversations b ON b.conversation_id = c.id
WHERE b.merged_into_id <> b.conversation_id;

UPDATE chat_conversations c
LEFT JOIN trips t ON t.id = c.trip_id AND t.deleted_at IS NULL
SET c.scope_trip_id = COALESCE(c.trip_id, 0)
WHERE c.last_message_at > UTC_TIMESTAMP(3) - INTERVAL 30 DAY
  AND (c.trip_id IS NULL OR t.id IS NOT NULL);
