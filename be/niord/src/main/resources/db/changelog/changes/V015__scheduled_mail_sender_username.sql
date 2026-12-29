--liquibase formatted sql
--changeset niord:015-scheduled-mail-sender-username splitStatements:true endDelimiter:;
-- The user name of the person who sent a mail from Niord (org.niord.core.mail.ScheduledMail), shown in the mail's
-- details. The sender column holds the person's address, which the person can change; the user name says which login
-- sent the mail. Null for a mail no person sent, such as a mailing list's, and for every row written before this
-- column existed, which nothing fills in afterwards.
--
-- Schema only, no data (D2). Once applied this changeset is never edited, its comments included: every database
-- records its checksum, which ChangelogChecksumPinTest pins.
ALTER TABLE public."ScheduledMail" ADD COLUMN "senderUsername" character varying(255);
