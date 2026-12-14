-- SQL Server, chỉ đọc. Gán @id cho thiết bị cần kiểm tra.
-- Ngày tính theo UTC+7. Khoảng trống chỉ tính trong từng ngày có dữ liệu.
SET NOCOUNT ON;
SET LOCK_TIMEOUT 3000;
DECLARE @id varchar(36) = NULL;
IF @id IS NULL THROW 50001, N'Cần gán @id cho thiết bị', 1;

SELECT firmware_version, telemetry_transport, telemetry_network, last_seen_at
FROM devices WHERE id=@id;

WITH r AS (
    SELECT (received_at+25200000)/86400000 d, received_at t, sampled_at s,
           LEFT(sample_id,32) b, completed, accepted_live
    FROM telemetry_receipts WHERE device_id=@id
), l AS (
    SELECT *, t-LAG(t) OVER(PARTITION BY d ORDER BY t) g
    FROM r WHERE accepted_live=1 AND completed=1
), a AS (
    SELECT d, COUNT(*) n, COUNT(DISTINCT b) boots, MIN(t) t1, MAX(t) t2,
           MAX(g) maxgap, SUM(IIF(g>10000,1,0)) gt10,
           SUM(IIF(g>30000,1,0)) gt30, SUM(IIF(g>120000,1,0)) gt120,
           MAX(t-s) ageMax, MIN(t-s) ageMin
    FROM l GROUP BY d
)
SELECT CONVERT(date,DATEADD(day,CAST(d AS int),'19700101')) dayVN,
       n, boots, t1, t2, maxgap, gt10, gt30, gt120, ageMax, ageMin,
       (SELECT COUNT(*) FROM r WHERE r.d=a.d AND completed=0) pending,
       (SELECT COUNT(*) FROM r WHERE r.d=a.d AND completed=1 AND accepted_live=0) nonlive,
       t2/60000-(t1+59999)/60000 mins,
       (SELECT COUNT(*) FROM telemetry_history WHERE device_id=@id
          AND utc_minute>=(t1+59999)/60000 AND utc_minute<t2/60000) covered
FROM a ORDER BY d;

WITH l AS (
    SELECT received_at t, TRY_CAST(SUBSTRING(sample_id,34,16) AS bigint) seq,
           received_at-sampled_at age,
           LAG(received_at) OVER(PARTITION BY (received_at+25200000)/86400000 ORDER BY received_at) t0,
           LEFT(sample_id,32) b,
           LAG(LEFT(sample_id,32)) OVER(PARTITION BY (received_at+25200000)/86400000 ORDER BY received_at) b0
    FROM telemetry_receipts WHERE device_id=@id AND completed=1 AND accepted_live=1
)
SELECT t0,t,t-t0 gapMs,IIF(b=b0,1,0) sameBoot,seq,age,
       (SELECT COUNT(*) FROM telemetry_receipts r
        WHERE r.device_id=@id AND r.received_at>t0 AND r.received_at<t) nonliveInGap
FROM l WHERE t-t0>30000 ORDER BY t;

SELECT MIN(utc_minute) firstMinute, MAX(utc_minute) lastMinute
FROM telemetry_history WHERE device_id=@id;
