SELECT 'daily-sales' AS violation
WHERE NOT EXISTS (
    SELECT 1 FROM projection_checkpoint WHERE projection_name = 'daily-sales'
)
UNION ALL
SELECT projection_name FROM projection_checkpoint
WHERE projection_name = 'daily-sales' AND last_event_id < 0;
