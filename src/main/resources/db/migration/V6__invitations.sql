ALTER TABLE list_users ADD COLUMN state VARCHAR(10) NOT NULL DEFAULT 'ACCEPTED';
ALTER TABLE list_users ADD CONSTRAINT list_users_state CHECK (state IN ('PENDING', 'ACCEPTED'));

CREATE TABLE group_invitations (
    group_id BIGINT NOT NULL REFERENCES review_groups(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    PRIMARY KEY (group_id, user_id)
);
CREATE INDEX group_invitations_user ON group_invitations(user_id);
CREATE INDEX list_users_user ON list_users(user_id);
