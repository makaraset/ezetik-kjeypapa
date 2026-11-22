-- CamDigi's scores, kept with each identity-verification attempt (2026-11-22).
--
-- RUN AS:  psql -v ON_ERROR_STOP=1 --single-transaction -f 010_pdl_identity_scores.sql
-- Idempotent: IF NOT EXISTS throughout. Adds columns only; no row is changed.
--
-- CamDigi answers a liveness check with four scores, each from 0 to 1
-- (CamDX's "CamDigiKey KYC Verification API", release V2.1.0, section 2.4):
-- how live the capture is, the capture's face against the ID card image and
-- against the national registry's, and the typed details against the
-- registry's. Until now only a capped excerpt of the reply was kept, and any
-- reply with error 0 counted as a pass. The scores are now what is judged,
-- against pdl.liveness.pass.*, and they are kept as columns so that the LPO
-- sees them and the pass marks can be reviewed against real attempts.
--
-- APPLY BEFORE DEPLOYING. SBF UAT runs with ddl-auto off and the entity maps
-- these columns, so without them every read of this table fails: the LPO's
-- review of any account request, the approval gate, and every face check.
--
-- double precision is what Hibernate creates for a Double on a dev database
-- with ddl-auto=update, so both paths give the same column.

ALTER TABLE public.pdl_identity_verification
    ADD COLUMN IF NOT EXISTS liveness_score      double precision,
    ADD COLUMN IF NOT EXISTS face_document_score double precision,
    ADD COLUMN IF NOT EXISTS face_moi_score      double precision,
    ADD COLUMN IF NOT EXISTS info_score          double precision,
    -- Names of the fields CamDigi says do not match, e.g. "dob,firstNameKh".
    -- Field names only, never what the customer typed.
    ADD COLUMN IF NOT EXISTS incorrect_fields    character varying(255);

-- error_kind now also carries why a judged attempt was not a pass:
--   INFO_MISMATCH | LIVENESS_LOW | FACE_DOCUMENT_LOW | FACE_MOI_LOW
--   ID_NOT_FOUND | ID_IMAGE_UNREADABLE | FACE_UNREADABLE | REFUSED
--   QUOTA | IP_NOT_ALLOWED | CAMDIGI_ERROR
-- beside the earlier UNREACHABLE | NO_REPLY | SERVER_ERROR | REJECTED |
-- BAD_REPLY | NOT_CONFIGURED | NOT_ELIGIBLE | STALE | INTERNAL. All fit its
-- 30 characters; no change to the column.
