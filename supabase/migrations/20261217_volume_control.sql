-- صوت جهاز الطفل بأمر الوالدين (صوت الوسائط)، ينفّذه Volume.kt في تطبيق أندرويد:
-- volume_level + volume_set_at: «اضبط الآن» يُطبَّق مرة لكل وقت ضبط جديد.
-- volume_locked: تثبيت الصوت على volume_level فلا يغيّره الطفل.
-- volume_max: أعلى نسبة مسموحة (100 = بلا حد).
-- الوالد يعدّلها بسياسة children القائمة، والطفل يقرؤها فقط.
alter table public.children
  add column if not exists volume_level smallint check (volume_level between 0 and 100),
  add column if not exists volume_set_at timestamptz,
  add column if not exists volume_locked boolean not null default false,
  add column if not exists volume_max smallint not null default 100 check (volume_max between 0 and 100);
comment on column public.children.volume_level is 'مستوى صوت الوسائط الذي حدده الوالد (0–100، فارغ = لم يُحدَّد)';
comment on column public.children.volume_set_at is 'وقت آخر «اضبط الآن»: يطبّق الجهاز المستوى مرة لكل قيمة جديدة';
comment on column public.children.volume_locked is 'تثبيت الصوت على volume_level فلا يغيّره الطفل';
comment on column public.children.volume_max is 'أعلى نسبة مسموحة لصوت الوسائط (100 = بلا حد)';
