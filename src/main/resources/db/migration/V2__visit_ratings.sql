ALTER TABLE visits ADD COLUMN food_rating INTEGER CHECK (food_rating BETWEEN 1 AND 10);
ALTER TABLE visits ADD COLUMN atmosphere_rating INTEGER CHECK (atmosphere_rating BETWEEN 1 AND 10);
ALTER TABLE visits ADD COLUMN service_rating INTEGER CHECK (service_rating BETWEEN 1 AND 10);
