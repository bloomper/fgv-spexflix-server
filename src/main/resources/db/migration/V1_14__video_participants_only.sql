-- A video for participants is shown only to members active in one of its spex (Spexregister) and to editors; it is
-- never offered to Spexipedia or Spexify.
ALTER TABLE video
    ADD COLUMN participants_only BIT NOT NULL DEFAULT 0;
