-- Initial tables for a new iSOL database. Domain migrations are applied separately.

CREATE DATABASE isol_external CHARACTER SET utf8mb4;
USE isol_external;

CREATE TABLE `account` (
  `id` int NOT NULL AUTO_INCREMENT,
  `account_num` varchar(255) NOT NULL,
  `balance` int DEFAULT NULL,
  `status` int NOT NULL,
  `user_sn` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_20mg37dn97899fquqomy38gjg` (`account_num`)
) ENGINE=InnoDB;

CREATE TABLE `account_history` (
  `id` int NOT NULL AUTO_INCREMENT,
  `amount` int NOT NULL,
  `create_date` datetime(6) NOT NULL,
  `message_code` int DEFAULT NULL,
  `receiver_account_num` varchar(255) NOT NULL,
  `receiver_balance` int DEFAULT NULL,
  `sender_account_num` varchar(255) NOT NULL,
  `sender_balance` int DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `corp_code` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `corp_code` int NOT NULL,
  `corp_name` varchar(255) DEFAULT NULL,
  `stock_code` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_lc2qlaj2vwnperijs01teablu` (`corp_code`),
  UNIQUE KEY `UK_sk3u6i1pb91i4vrsla2tn5km8` (`stock_code`)
) ENGINE=InnoDB;

CREATE DATABASE isol_allowance CHARACTER SET utf8mb4;
USE isol_allowance;

CREATE TABLE `monthly_allowance` (
  `id` int NOT NULL AUTO_INCREMENT,
  `child_sn` bigint DEFAULT NULL,
  `create_date` datetime(6) DEFAULT NULL,
  `due_date` datetime(6) DEFAULT NULL,
  `parents_sn` bigint DEFAULT NULL,
  `price` int DEFAULT NULL,
  `status` int DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `temporal_allowance` (
  `id` int NOT NULL AUTO_INCREMENT,
  `child_sn` bigint DEFAULT NULL,
  `content` varchar(255) DEFAULT NULL,
  `create_date` datetime(6) DEFAULT NULL,
  `due_date` datetime(6) DEFAULT NULL,
  `parents_sn` bigint DEFAULT NULL,
  `price` int DEFAULT NULL,
  `status` int DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE DATABASE isol_invest CHARACTER SET utf8mb4;
USE isol_invest;

CREATE TABLE `invest_proposal` (
  `id` int NOT NULL AUTO_INCREMENT,
  `child_sn` bigint DEFAULT NULL,
  `create_date` datetime(6) NOT NULL,
  `message` varchar(255) DEFAULT NULL,
  `parent_sn` bigint DEFAULT NULL,
  `quantity` smallint NOT NULL,
  `status` smallint NOT NULL,
  `ticker` varchar(12) NOT NULL,
  `trading_code` smallint NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `invest_proposal_response` (
  `id` int NOT NULL AUTO_INCREMENT,
  `create_date` datetime(6) NOT NULL,
  `message` varchar(255) DEFAULT NULL,
  `proposal_id` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_npm733il403lv5xl4h9pnc2o` (`proposal_id`)
) ENGINE=InnoDB;

CREATE TABLE `portfolio` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_num` varchar(255) NOT NULL,
  `average_price` int DEFAULT NULL,
  `quantity` smallint DEFAULT NULL,
  `ticker` varchar(12) DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `stock_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_num` varchar(13) NOT NULL,
  `create_date` datetime(6) NOT NULL,
  `quantity` smallint NOT NULL,
  `stock_price` int NOT NULL,
  `ticker` varchar(12) DEFAULT NULL,
  `trading_code` smallint NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `stock_list` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `ticker` varchar(12) DEFAULT NULL,
  `user_sn` bigint NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE DATABASE isol_loan CHARACTER SET utf8mb4;
USE isol_loan;

CREATE TABLE `loan` (
  `id` int NOT NULL AUTO_INCREMENT,
  `amount` int NOT NULL,
  `balance` int NOT NULL,
  `child_id` bigint DEFAULT NULL,
  `create_date` datetime(6) NOT NULL,
  `due_date` datetime(6) NOT NULL,
  `interest_rate` double DEFAULT NULL,
  `message` varchar(255) DEFAULT NULL,
  `parent_id` bigint DEFAULT NULL,
  `period` int NOT NULL,
  `status` int NOT NULL,
  `title` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `LoanHistory` (
  `id` bigint NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB;

CREATE TABLE `LoanHistory_SEQ` (
  `next_val` bigint DEFAULT NULL
) ENGINE=InnoDB;

INSERT INTO LoanHistory_SEQ (next_val) VALUES (1);

CREATE DATABASE isol_mission CHARACTER SET utf8mb4;
USE isol_mission;

CREATE TABLE `mission` (
  `id` int unsigned NOT NULL AUTO_INCREMENT,
  `child_sn` bigint unsigned NOT NULL,
  `complete_date` timestamp NULL DEFAULT NULL,
  `content` varchar(60) NOT NULL,
  `create_date` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `due_date` timestamp NULL DEFAULT NULL,
  `parents_sn` bigint unsigned NOT NULL,
  `price` mediumint unsigned NOT NULL,
  `status` tinyint unsigned NOT NULL,
  PRIMARY KEY (`id`),
  CONSTRAINT `mission_chk_1` CHECK ((`status` in (1,2,3,4,5,6)))
) ENGINE=InnoDB;

DELIMITER //
CREATE PROCEDURE update_mission_expiration()
BEGIN
    UPDATE mission
    SET status = 5, complete_date = COALESCE(complete_date, CURRENT_TIMESTAMP)
    WHERE status IN (1, 2, 3) AND due_date < CURRENT_TIMESTAMP;

    UPDATE mission
    SET complete_date = CURRENT_TIMESTAMP
    WHERE status IN (4, 5) AND complete_date IS NULL;
END//
DELIMITER ;

CREATE DATABASE isol_user CHARACTER SET utf8mb4;
USE isol_user;

CREATE TABLE `child` (
  `id` int NOT NULL AUTO_INCREMENT,
  `account_info` varchar(255) NOT NULL,
  `birth_date` date NOT NULL,
  `name` varchar(255) NOT NULL,
  `phone_num` varchar(255) NOT NULL,
  `profile_id` tinyint unsigned NOT NULL DEFAULT '1',
  `score` tinyint unsigned NOT NULL DEFAULT '50',
  `serial_num` bigint unsigned NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_kygrcnf4typak21iui7rfm03l` (`phone_num`),
  UNIQUE KEY `UK_kfvkws9fwx2ib99e1phel2ew0` (`serial_num`),
  CONSTRAINT `child_chk_1` CHECK (((`score` >= 0) and (`score` <= 100)))
) ENGINE=InnoDB;

CREATE TABLE `parents` (
  `id` int NOT NULL AUTO_INCREMENT,
  `account_info` varchar(255) NOT NULL,
  `birth_date` date NOT NULL,
  `name` varchar(255) NOT NULL,
  `phone_num` varchar(255) NOT NULL,
  `profile_id` tinyint unsigned NOT NULL DEFAULT '1',
  `serial_num` bigint unsigned NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_5dxjj0x7l51rg1u3f4uedf7f6` (`phone_num`),
  UNIQUE KEY `UK_py69j04lf14boymm76lusqxbh` (`serial_num`)
) ENGINE=InnoDB;

CREATE TABLE `child_manage` (
  `id` int unsigned NOT NULL AUTO_INCREMENT,
  `base_rate` float NOT NULL,
  `invest_limit` mediumint unsigned DEFAULT NULL,
  `loan_limit` mediumint unsigned DEFAULT NULL,
  `child_sn` bigint unsigned NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK_fly6v86njl72rmvy1botjcbrs` (`child_sn`),
  CONSTRAINT `child_manage_child_fk` FOREIGN KEY (`child_sn`) REFERENCES `child` (`serial_num`),
  CONSTRAINT `child_manage_chk_1` CHECK ((`base_rate` >= 0))
) ENGINE=InnoDB;

CREATE TABLE `family` (
  `id` int NOT NULL AUTO_INCREMENT,
  `parents_alias` varchar(15) DEFAULT NULL,
  `child_sn` bigint unsigned NOT NULL,
  `parents_sn` bigint unsigned NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKqja7aeow80jymt73xankb2nwl` (`parents_sn`,`child_sn`),
  KEY `family_child_fk` (`child_sn`),
  CONSTRAINT `family_child_fk` FOREIGN KEY (`child_sn`) REFERENCES `child` (`serial_num`),
  CONSTRAINT `family_parent_fk` FOREIGN KEY (`parents_sn`) REFERENCES `parents` (`serial_num`)
) ENGINE=InnoDB;

CREATE TABLE user_serial (
    serial_num BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY
) ENGINE=InnoDB AUTO_INCREMENT=10000;

DELIMITER //
CREATE PROCEDURE generate_serial_num(OUT next_serial BIGINT)
BEGIN
    INSERT INTO user_serial (serial_num) VALUES (NULL);
    SET next_serial = LAST_INSERT_ID();
END//
DELIMITER ;

CREATE DATABASE isol_activity CHARACTER SET utf8mb4;
