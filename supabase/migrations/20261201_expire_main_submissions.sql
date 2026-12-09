-- طلبات المهام الرئيسية المعلّقة تُغلق تلقائيًا بعد انتهاء يومها (بتوقيت الرياض):
-- المهمة الرئيسية يومية، فتأكيدها بعد يومها لا يفيد، وبقاؤها يملأ «بانتظار مراجعتك».
-- الحالة الجديدة expired لا تمنح وقتًا ولا تُظهر للطفل رسالة «أعد المهمة».

alter table public.submissions drop constraint if exists submissions_status_check;
alter table public.submissions add constraint submissions_status_check
  check (status = any (array['pending', 'approved', 'rejected', 'expired']));

create or replace function public.expire_main_submissions()
returns integer language plpgsql security definer set search_path to 'public' as $$
declare n integer;
begin
  update submissions set status = 'expired', reviewed_at = now()
   where kind = 'main' and status = 'pending'
     and day < (now() at time zone 'Asia/Riyadh')::date;
  get diagnostics n = row_count;
  return n;
end $$;
revoke all on function public.expire_main_submissions() from public, anon, authenticated;

-- منتصف الليل بتوقيت الرياض (21:00 UTC)، وبعده بساعة احتياطًا
select cron.unschedule('expire-main-submissions') where exists (select 1 from cron.job where jobname = 'expire-main-submissions');
select cron.schedule('expire-main-submissions', '1 21,22 * * *', 'select public.expire_main_submissions()');

-- إغلاق المتراكم الآن
select public.expire_main_submissions();
