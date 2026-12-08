ALTER TABLE classroom_groups ADD COLUMN usb_block_enabled BOOLEAN NOT NULL DEFAULT 0;
ALTER TABLE pc_master ADD COLUMN exam_usb_block_state VARCHAR(32);
ALTER TABLE pc_master ADD COLUMN exam_usb_block_detail VARCHAR(255);
