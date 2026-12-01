-- المهام الرئيسية يومية: طلب معلّق واحد لكل مهمة في اليوم الواحد،
-- حتى لا يمنع طلبٌ معلّق من يوم سابق إرسالَ طلب اليوم.
-- بقية المهام (حفظ، متن، رسم، منزلية) تبقى بطلب معلّق واحد للمهمة.
drop index if exists public.submissions_one_pending;
create unique index submissions_one_pending
  on public.submissions (task_id) where status = 'pending' and kind <> 'main';
create unique index submissions_one_pending_main
  on public.submissions (task_id, day) where status = 'pending' and kind = 'main';
