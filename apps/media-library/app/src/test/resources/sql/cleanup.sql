TRUNCATE app_user, media, account_authorization, spring_session RESTART IDENTITY CASCADE;
ALTER SEQUENCE inventory_epoch_seq RESTART WITH 1;
