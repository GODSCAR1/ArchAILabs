SELECT aggregate_id
FROM outbox_event
WHERE event_type = 'order.imported.v1'
GROUP BY aggregate_id
HAVING count(*) > 1;
