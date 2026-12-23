-- Cancelled interviews stay as a marker: a scheduling event that arrives after them must not give access.
ALTER TABLE interview_ref ADD COLUMN cancelled BOOLEAN NOT NULL DEFAULT false;
