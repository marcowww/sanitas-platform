-- Identifies which reservation created a block, so a late release of an earlier reservation cannot
-- delete a newer block for the same carer and shift (#80). NULL for blocks created without a token.
ALTER TABLE carer_availability_blocks
    ADD COLUMN block_token VARCHAR(128);
