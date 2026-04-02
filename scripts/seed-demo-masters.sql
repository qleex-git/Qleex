-- Demo masters for local development (all in Ekaterinburg)
-- Run: docker exec -i qleex-postgres psql -U qleex -d qleex < scripts/seed-demo-masters.sql

INSERT INTO users (id, role, name, account_context) VALUES
('a0000001-0000-0000-0000-000000000001','MASTER','Анна Волкова','MASTER'),
('a0000002-0000-0000-0000-000000000002','MASTER','Мария Козлова','MASTER'),
('a0000003-0000-0000-0000-000000000003','MASTER','Елена Смирнова','MASTER'),
('a0000004-0000-0000-0000-000000000004','MASTER','Дарья Иванова','MASTER')
ON CONFLICT (id) DO NOTHING;

INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, verified, account_context) VALUES
(gen_random_uuid(),'a0000001-0000-0000-0000-000000000001','PHONE','+79991000001',true,'MASTER'),
(gen_random_uuid(),'a0000002-0000-0000-0000-000000000002','PHONE','+79991000002',true,'MASTER'),
(gen_random_uuid(),'a0000003-0000-0000-0000-000000000003','PHONE','+79991000003',true,'MASTER'),
(gen_random_uuid(),'a0000004-0000-0000-0000-000000000004','PHONE','+79991000004',true,'MASTER')
ON CONFLICT DO NOTHING;

INSERT INTO master_profiles (id, user_id, display_name, city, city_id, timezone, bio, slug, is_active, is_featured, cancellation_window_hours, buffer_minutes, profile_completeness_percent) VALUES
('b0000001-0000-0000-0000-000000000001','a0000001-0000-0000-0000-000000000001','Анна Волкова','Екатеринбург','ekaterinburg','Asia/Yekaterinburg','Колорист и стилист с 8-летним опытом. Балаяж, аиртач, шатуш.','anna-volkova',true,true,24,15,90),
('b0000002-0000-0000-0000-000000000002','a0000002-0000-0000-0000-000000000002','Мария Козлова','Екатеринбург','ekaterinburg','Asia/Yekaterinburg','Nail-мастер, дизайн ногтей любой сложности.','maria-kozlova',true,true,12,0,80),
('b0000003-0000-0000-0000-000000000003','a0000003-0000-0000-0000-000000000003','Елена Смирнова','Екатеринбург','ekaterinburg','Asia/Yekaterinburg','Визажист для свадеб и вечерних образов.','elena-smirnova',true,false,24,10,85),
('b0000004-0000-0000-0000-000000000004','a0000004-0000-0000-0000-000000000004','Дарья Иванова','Екатеринбург','ekaterinburg','Asia/Yekaterinburg','Массажист, 5 лет опыта. Классический и расслабляющий массаж.','darya-ivanova',true,false,6,10,75)
ON CONFLICT (id) DO NOTHING;

INSERT INTO master_services (id, master_id, name, price_kopecks, duration_minutes, sort_order, is_active, category) VALUES
(gen_random_uuid(),'b0000001-0000-0000-0000-000000000001','Женская стрижка',350000,60,0,true,'HAIR'),
(gen_random_uuid(),'b0000001-0000-0000-0000-000000000001','Балаяж',850000,180,1,true,'HAIR'),
(gen_random_uuid(),'b0000001-0000-0000-0000-000000000001','Укладка',250000,45,2,true,'HAIR'),
(gen_random_uuid(),'b0000002-0000-0000-0000-000000000002','Маникюр с покрытием',250000,90,0,true,'NAILS'),
(gen_random_uuid(),'b0000002-0000-0000-0000-000000000002','Педикюр',300000,75,1,true,'NAILS'),
(gen_random_uuid(),'b0000003-0000-0000-0000-000000000003','Вечерний макияж',500000,120,0,true,'MAKEUP'),
(gen_random_uuid(),'b0000003-0000-0000-0000-000000000003','Свадебный макияж',800000,150,1,true,'MAKEUP'),
(gen_random_uuid(),'b0000004-0000-0000-0000-000000000004','Классический массаж',400000,60,0,true,'MASSAGE'),
(gen_random_uuid(),'b0000004-0000-0000-0000-000000000004','Расслабляющий массаж',450000,90,1,true,'MASSAGE');

-- Schedules Mon-Fri for all
INSERT INTO master_schedules (id, master_id, day_of_week, start_time, end_time)
SELECT gen_random_uuid(), mp.id, d.day, '10:00'::time, '19:00'::time
FROM (VALUES ('b0000001-0000-0000-0000-000000000001'::uuid),('b0000002-0000-0000-0000-000000000002'::uuid),('b0000003-0000-0000-0000-000000000003'::uuid),('b0000004-0000-0000-0000-000000000004'::uuid)) AS mp(id)
CROSS JOIN (VALUES ('MONDAY'),('TUESDAY'),('WEDNESDAY'),('THURSDAY'),('FRIDAY')) AS d(day);

-- Saturday for Anna & Maria
INSERT INTO master_schedules (id, master_id, day_of_week, start_time, end_time) VALUES
(gen_random_uuid(),'b0000001-0000-0000-0000-000000000001','SATURDAY','11:00','17:00'),
(gen_random_uuid(),'b0000002-0000-0000-0000-000000000002','SATURDAY','10:00','16:00');
