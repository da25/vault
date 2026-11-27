TRUNCATE app_user, media, real_debrid_device_authorization, spring_session RESTART IDENTITY CASCADE;
ALTER SEQUENCE inventory_epoch_seq RESTART WITH 1;
