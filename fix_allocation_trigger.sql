-- Lamma: fix for the bill item allocation trigger (run once on an existing database).
-- It only replaces trg_bis_allocation_ins: no table, row or other object is changed.
--
-- The bug: changing a claim runs INSERT ... ON DUPLICATE KEY UPDATE, which fires this BEFORE INSERT
-- trigger first. The old trigger counted the user's own existing row too, so raising (or lowering)
-- a claim on an item was refused as "allocations exceed the item total".
-- The fix: count only the other users' allocations for the item (primary key is user_id + item_id).
--
-- Run:  mysql -u root -p < fix_allocation_trigger.sql      (or open it in MySQL Workbench and run all)

USE lamma;

DROP TRIGGER IF EXISTS trg_bis_allocation_ins;

DELIMITER $$
CREATE TRIGGER trg_bis_allocation_ins
BEFORE INSERT ON bill_item_selection
FOR EACH ROW
BEGIN
  DECLARE v_item_total DECIMAL(14,2);
  DECLARE v_allocated  DECIMAL(14,2);

  SELECT quantity * unit_price INTO v_item_total
    FROM bill_item WHERE item_id = NEW.item_id;

  -- everyone else's share: INSERT ... ON DUPLICATE KEY UPDATE also fires this trigger, so the user's own
  -- existing row (primary key user_id + item_id) must not be counted, or changing a claim is wrongly refused
  SELECT COALESCE(SUM(allocated_amount), 0) INTO v_allocated
    FROM bill_item_selection WHERE item_id = NEW.item_id AND user_id <> NEW.user_id;

  IF v_allocated + NEW.allocated_amount > v_item_total THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'allocations exceed the item total';
  END IF;
END$$
DELIMITER ;
