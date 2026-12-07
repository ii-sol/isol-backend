ALTER TABLE account ADD CONSTRAINT uq_isol_account_owner_status UNIQUE (user_sn, status);
