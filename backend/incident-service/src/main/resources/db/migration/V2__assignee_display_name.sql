-- Display name snapshot of the assignee (the UI shows full names; users live in auth-service).
ALTER TABLE incident ADD COLUMN assignee_full_name VARCHAR(120);
