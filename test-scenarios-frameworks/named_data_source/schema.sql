-- comprehensive also defines `mood`, so both databases generate a MoodAdapter bean.
CREATE TYPE mood AS ENUM ('calm', 'stormy');

CREATE TABLE reading (
  id INT PRIMARY KEY,
  value TEXT NOT NULL,
  mood mood
);
