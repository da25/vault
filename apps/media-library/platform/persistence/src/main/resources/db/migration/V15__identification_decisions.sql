-- Existing observations predate explicit decision versions and reason codes.
ALTER TABLE identification_observation
    ADD COLUMN identification_version INTEGER NOT NULL DEFAULT 1 CHECK (identification_version > 0),
    ADD COLUMN unresolved_reason TEXT;

UPDATE identification_observation SET unresolved_reason = 'UNSPECIFIED' WHERE status = 'UNRESOLVED';

ALTER TABLE identification_observation ADD CONSTRAINT identification_unresolved_reason CHECK (
    (status = 'UNRESOLVED') = (unresolved_reason IS NOT NULL)
    AND unresolved_reason IN ('UNSUPPORTED_CONTENT', 'MULTIPLE_MOVIES', 'AMBIGUOUS', 'NO_MATCH', 'UNSPECIFIED')
);

-- Keep the API's existing labels. Unknown values carry no reliable resolution.
UPDATE entry_identification
SET video_resolution = CASE lower(btrim(video_resolution))
    WHEN 'sd' THEN 'SD' WHEN '480p' THEN '480p' WHEN '576p' THEN '576p'
    WHEN '720p' THEN '720p' WHEN 'hd' THEN '720p'
    WHEN '1080p' THEN '1080p' WHEN 'full hd' THEN '1080p' WHEN 'fhd' THEN '1080p'
    WHEN '1440p' THEN '1440p'
    WHEN '2160p' THEN '2160p' WHEN '4k' THEN '2160p' WHEN 'uhd' THEN '2160p'
    WHEN '4320p' THEN '4320p' WHEN '8k' THEN '4320p'
END
WHERE video_resolution IS NOT NULL;

ALTER TABLE entry_identification ADD CONSTRAINT identification_video_resolution CHECK (
    video_resolution IN ('SD', '480p', '576p', '720p', '1080p', '1440p', '2160p', '4320p')
);
