-- What Spexflix did by itself was logged under Spexify's name. Only those entries have the subject "system": a person's
-- subject is their id in Keycloak, and a service account's its client id.
UPDATE audit_entry SET actor_name = 'Spexflix' WHERE actor_subject = 'system' AND actor_name = 'Spexify';
