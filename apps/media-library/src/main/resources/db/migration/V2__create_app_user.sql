CREATE TABLE app_user (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    issuer TEXT NOT NULL,
    subject TEXT NOT NULL,
    email TEXT NOT NULL,
    display_name TEXT,
    UNIQUE (issuer, subject)
);
