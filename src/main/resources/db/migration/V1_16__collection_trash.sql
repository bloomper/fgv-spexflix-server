-- Collections go to the trash like videos: one that was removed, or merged into another, can be restored.
ALTER TABLE video_collection
    ADD COLUMN trashed_at DATETIME(6) NULL AFTER description;
