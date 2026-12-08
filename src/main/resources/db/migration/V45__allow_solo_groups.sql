-- 1인 여행 허용: 그룹 정원 하한을 2명에서 1명으로 낮춘다.
ALTER TABLE groups
    DROP CONSTRAINT chk_groups_max_members;

ALTER TABLE groups
    ADD CONSTRAINT chk_groups_max_members CHECK (max_members BETWEEN 1 AND 6);
