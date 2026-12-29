--liquibase formatted sql
--changeset niord:016-change-record splitStatements:true endDelimiter:;
-- Who changed what, and when (org.niord.core.changes.ChangeRecord): one row per change of a setting, a mailing list,
-- a contact, a domain, a message series, a user or a firing schedule or period, written in the change's own
-- transaction, or right after Keycloak has made the change for what Keycloak holds. The application only adds rows.
--
-- username, domainId and objectKey (the id people know the changed thing by: a setting's key, a list's, domain's or
-- series' id, a contact's address, a login) are text without foreign keys, so a row outlives what it names. username
-- is null when no person is known. detail is JSON: the old and the new value of what changed, never a password.
-- kind, action and actorKind hold the names of Java enums and have no CHECK, so a new name needs no changeset.
-- created is with time zone, so no node's JVM zone reads it.
--
-- Schema only, no data (D2): the table starts empty and nothing is filled in for earlier changes. Once applied
-- this changeset is never edited, its comments included: every database records its checksum, which
-- ChangelogChecksumPinTest pins.
CREATE SEQUENCE public."ChangeRecord_SEQ" START WITH 1 INCREMENT BY 50;
CREATE TABLE public."ChangeRecord" (
    id integer NOT NULL,
    created timestamp(6) with time zone NOT NULL,
    username character varying(255),
    "actorKind" character varying(255) NOT NULL,
    "domainId" character varying(255),
    kind character varying(255) NOT NULL,
    "objectKey" character varying(255) NOT NULL,
    action character varying(255) NOT NULL,
    detail text,
    CONSTRAINT "ChangeRecord_pkey" PRIMARY KEY (id)
);
CREATE INDEX "ChangeRecord_object_idx" ON public."ChangeRecord" (kind, "objectKey", created);
