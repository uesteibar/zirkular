-- Where a human opens the session that holds the claim. Set by the claimer.
ALTER TABLE issues ADD COLUMN claim_url TEXT;
