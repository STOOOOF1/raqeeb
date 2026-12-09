-- التسميع الآلي لمهام القرآن (محرك «تلاوة» على جهاز الطفل)
-- • تسميع بلا أخطاء مؤكدة ← claim_hifz: إنجاز معتمد تلقائيًا ورصيد جاهز وتقدّم في المهمة، وإشعار للوالد
-- • اعتراض الطفل على تنبيهات المصحح ← إنجاز معلّق عادي مع التسجيل وقائمة التنبيهات في auto_check

alter table submissions add column if not exists auto boolean not null default false;
alter table submissions add column if not exists auto_check jsonb;
alter table children add column if not exists auto_hifz boolean not null default true;

-- p_id: معرّف من الجهاز يصير معرّف الرصيد، فيكون التنفيذ المتكرر بلا أثر (كما في claim_quick)
create or replace function public.claim_hifz(p_task uuid, p_day date, p_from int, p_to int, p_id uuid default null)
returns grants
language plpgsql
security definer
set search_path to 'public'
as $function$
declare t tasks; c children; n int; g grants;
begin
  if p_id is not null then
    select * into g from grants where id = p_id and child_id = my_child();
    if g.id is not null then return g; end if;
  end if;
  select * into t from tasks where id = p_task and child_id = my_child() and active and kind = 'quran' for update;
  if t.id is null then raise exception 'المهمة غير متاحة'; end if;
  if abs(p_day - current_date) > 2 then raise exception 'تاريخ الجهاز غير صحيح'; end if;
  select * into c from children where id = t.child_id;
  if not c.auto_hifz then raise exception 'الإجازة الآلية موقوفة، أرسل تسميعك لوالديك'; end if;
  if p_from is distinct from t.progress or p_to <= p_from or p_to - p_from > greatest(t.unit_size, 1) * 4 then
    raise exception 'المقطع لا يطابق تقدّمك في المهمة';
  end if;
  if exists (select 1 from submissions where task_id = p_task and status = 'pending') then
    raise exception 'لهذه المهمة تسميع بانتظار والديك';
  end if;
  select count(*) into n from submissions where child_id = c.id and day = p_day
    and kind in ('quran','matn','chore','draw') and status <> 'rejected';
  if n >= c.max_extra_per_day then raise exception 'بلغت الحد اليومي لهذه المهام'; end if;
  insert into submissions (family_id, child_id, task_id, kind, day, status, reviewed_at, auto, units_from, units_to)
    values (t.family_id, c.id, t.id, 'quran', p_day, 'approved', now(), true, p_from, p_to);
  update tasks set progress = greatest(progress, p_to) where id = t.id;
  insert into grants (id, family_id, child_id, source, title, task_id, minutes, status, with_breaks)
    values (coalesce(p_id, gen_random_uuid()), t.family_id, c.id, 'task', t.title, t.id, t.reward_min, 'ready', true)
    returning * into g;
  return g;
end $function$;

revoke all on function public.claim_hifz(uuid, date, int, int, uuid) from public, anon;
grant execute on function public.claim_hifz(uuid, date, int, int, uuid) to authenticated;

-- الإشعار: يضاف فرع للتسميع المجاز آليًا (كان يرسل للإنجاز المعلّق فقط)
create or replace function public.notify_push()
returns trigger
language plpgsql
security definer
set search_path to 'public'
as $function$
declare cname text; ttitle text; nm text; mins int;
begin
  select name into cname from children where id = new.child_id;
  if tg_table_name = 'messages' then
    if new.sender <> 'child' then return new; end if;
    if new.room = 'family' then
      nm := coalesce(nullif(new.sender_name, ''), cname, 'أحد الأبناء');
      perform send_push(jsonb_build_object('family_id', new.family_id, 'title', 'مجموعة الأسرة 👨‍👩‍👧',
        'body', nm || ': ' || case when new.kind = 'audio' then 'رسالة صوتية 🎤' else left(new.body, 140) end, 'tag', 'msg-family'));
      return new;
    end if;
    perform send_push(jsonb_build_object('family_id', new.family_id, 'title', 'رسالة من ' || coalesce(cname, 'طفلك'),
      'body', case when new.kind = 'audio' then 'رسالة صوتية 🎤' else left(new.body, 140) end, 'tag', 'msg-' || new.child_id));
  else
    select title, reward_min into ttitle, mins from tasks where id = new.task_id;
    if new.status = 'approved' and new.auto then
      perform send_push(jsonb_build_object('family_id', new.family_id, 'title', '✅ ' || coalesce(cname, 'طفلك') || ' سمّع بلا أخطاء',
        'body', coalesce(ttitle, '') || ' — أُجيز آليًا وكسب ' || coalesce(mins, 0) || ' دقيقة', 'tag', 'sub-' || new.id));
      return new;
    end if;
    if new.status <> 'pending' then return new; end if;
    perform send_push(jsonb_build_object('family_id', new.family_id, 'title', coalesce(cname, 'طفلك') || ' أنجز مهمة',
      'body', coalesce(ttitle, '') || case when new.auto_check is not null then ' — يعترض على المصحح الآلي، بانتظار مراجعتك' else ' — بانتظار مراجعتك' end,
      'tag', 'sub-' || new.id));
  end if;
  return new;
exception when others then return new;
end $function$;
