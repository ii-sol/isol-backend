CREATE TABLE IF NOT EXISTS mission_score_grant (
    mission_id INT UNSIGNED NOT NULL,
    child_sn BIGINT UNSIGNED NOT NULL,
    granted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (mission_id)
);

DELIMITER //
CREATE PROCEDURE IF NOT EXISTS apply_mission_score_grant(IN p_mission_id INT UNSIGNED, IN p_child_sn BIGINT UNSIGNED)
SQL SECURITY DEFINER
BEGIN
    DECLARE v_granted_child BIGINT UNSIGNED;
    DECLARE v_duplicate BOOLEAN DEFAULT FALSE;
    IF NOT EXISTS (SELECT 1 FROM child WHERE serial_num = p_child_sn) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Mission score recipient not found';
    END IF;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1062 SET v_duplicate = TRUE;
        INSERT INTO mission_score_grant (mission_id, child_sn) VALUES (p_mission_id, p_child_sn);
    END;
    IF v_duplicate THEN
        SELECT child_sn INTO v_granted_child
        FROM mission_score_grant
        WHERE mission_id = p_mission_id
        FOR UPDATE;
        IF v_granted_child <> p_child_sn THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Mission score recipient mismatch';
        END IF;
    ELSE
        UPDATE child SET score = LEAST(score + 1, 100) WHERE serial_num = p_child_sn;
    END IF;
END//
DELIMITER ;
