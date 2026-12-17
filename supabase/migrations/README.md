# ترحيلات قاعدة البيانات

الترحيلات تُطبَّق على مشروع Supabase مباشرة، وهذه نسخة مرجعية منها في المستودع.

- `trips_and_family_games` + `ahnbj_norm_fix` + `trips_revoke_internal` (2026-11-22): جداول «رحلاتنا» (`trips`، `trip_answers`، `children.trips_enabled`) والألعاب العائلية (`game_rooms`، `game_players`، `game_answers`) ودوالها `game_*`. انظر SYSTEM.md.
- `20261125_stale_pause.sql` (2026-11-25): الإيقاف المؤقت لا يتجاوز يومه (`pause_is_stale`، وتعديل `pause_time` و`start_grant`)، مع مسح الإيقافات المعلّقة القديمة.
- `20261201_main_pending_per_day.sql` (2026-12-01): قيد الطلب المعلّق للمهام الرئيسية صار لكل يوم (`submissions_one_pending_main` على `task_id, day`)، فلا يمنع طلبٌ معلّق من الأمس طلبَ اليوم. بقية الأنواع على `submissions_one_pending` كما كانت.
- `20261201_expire_main_submissions.sql` (2026-12-01): حالة جديدة `expired` للطلبات، ودالة `expire_main_submissions()` تغلق طلبات المهام الرئيسية المعلّقة من الأيام السابقة، تشغّلها مهمة pg_cron `expire-main-submissions` عند منتصف الليل بتوقيت الرياض (ومرة بعده بساعة).
- `20261203_day_lock.sql` (2026-12-03): عمود `children.day_lock_at` للإغلاق الكامل لبقية اليوم (يُقفل الجهاز وواجهة رقيب حتى منتصف الليل، ويفتحه الوالد من الإعدادات).
- `20261217_volume_control.sql` (2026-12-17): أعمدة صوت جهاز الطفل في `children`: `volume_level` و`volume_set_at` («اضبط الآن»)، و`volume_locked` (تثبيت)، و`volume_max` (أعلى مستوى). ينفّذها `Volume.kt`.
