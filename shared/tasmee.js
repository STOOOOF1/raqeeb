'use strict';
// التسميع الآلي لمهام القرآن بمحرك «تلاوة» (github.com/yazinsai/tilawa — MIT) على الجهاز نفسه.
// • match(lines): يطابق آيات المقطع الملصوقة نصًا مع المصحف ← {surah, fromAyah, toAyah} أو null
// • engine(): يحمّل المحرك (النموذج الخفيف) مرة واحدة؛ ملفاته تُنزَّل أول مرة من tilawa.dev ثم تُحفظ في الجهاز
// • reciter(ref, ui): جلسة تسميع: الكلمات مخفية وتظهر عند قراءتها، وتُلوَّن الأخطاء، ويُسجَّل الصوت للاعتراض
window.CKTasmee = (() => {
  const BASE = new URL('../shared/vendor/tilawa/', location.href).href;

  // ---------- المصحف ----------
  let quranP = null;
  const quran = () => (quranP ||= fetch(BASE + 'quran.json').then((r) => { if (!r.ok) throw new Error('quran.json'); return r.json(); })
    .catch((e) => { quranP = null; throw e; }));

  // هيكل الكلمة: حروف بلا تشكيل ولا حروف مد ولا همزات، ليتطابق الرسم العثماني مع الإملائي
  // («ٱلصَّلَوٰةَ» و«الصلاة» كلاهما «لصله»)
  const skel = (s) => s.replace(/[ؐ-ًؚ-ٰٟۖ-ۭـ]/g, '')
    .replace(/[ٱأإآاىيوءئؤ]/g, '').replace(/ة/g, 'ه').replace(/[^ء-ي]/g, '');

  let index = null, basmala = '';
  async function idx() {
    if (index) return index;
    const Q = await quran(), m = new Map();
    Q.forEach((ayat, s) => ayat.forEach((t, a) => {
      const k = skel(t);
      if (!m.has(k)) m.set(k, []);
      m.get(k).push([s + 1, a + 1]);
    }));
    basmala = skel(Q[0][0]);
    return (index = m);
  }
  const chain = (m, keys) => {
    for (const [s, a] of m.get(keys[0]) || []) {
      if (keys.every((k, i) => (m.get(k) || []).some(([s2, a2]) => s2 === s && a2 === a + i))) return { surah: s, fromAyah: a, toAyah: a + keys.length - 1 };
    }
    return null;
  };
  // كل سطر آية؛ البسملة في أول السورة (غير الفاتحة) ليست آية فتُتجاوز إن لم يتصل بها المقطع
  async function match(lines) {
    try {
      const m = await idx();
      const keys = lines.map(skel).filter(Boolean);
      if (!keys.length) return null;
      return chain(m, keys) || (keys.some((k) => k === basmala) ? chain(m, keys.filter((k) => k !== basmala)) : null);
    } catch { return null; }
  }
  // عدد الأسطر المعروفة في نص المهمة (لتلميح محرر المهام)
  async function coverage(lines) {
    const m = await idx();
    const keys = lines.map(skel).filter((k) => k && k !== basmala);
    return { known: keys.filter((k) => m.has(k)).length, total: keys.length };
  }
  async function words(ref) {
    const Q = await quran(), out = [];
    // علامات الضبط العثمانية الصغيرة (U+06D6–06ED) لا تعرضها خطوط الأجهزة غالبًا فتظهر مربعات: تُحذف للعرض فقط
    for (let a = ref.fromAyah; a <= ref.toAyah; a++) Q[ref.surah - 1][a - 1].split(' ').forEach((t, i) => out.push({ ayah: a, word: i + 1, text: t.replace(/[\u06D6-\u06ED]/g, '') }));
    return out;
  }

  const SURAHS = ['الفاتحة', 'البقرة', 'آل عمران', 'النساء', 'المائدة', 'الأنعام', 'الأعراف', 'الأنفال', 'التوبة', 'يونس', 'هود', 'يوسف', 'الرعد', 'إبراهيم', 'الحجر', 'النحل', 'الإسراء', 'الكهف', 'مريم', 'طه', 'الأنبياء', 'الحج', 'المؤمنون', 'النور', 'الفرقان', 'الشعراء', 'النمل', 'القصص', 'العنكبوت', 'الروم', 'لقمان', 'السجدة', 'الأحزاب', 'سبأ', 'فاطر', 'يس', 'الصافات', 'ص', 'الزمر', 'غافر', 'فصلت', 'الشورى', 'الزخرف', 'الدخان', 'الجاثية', 'الأحقاف', 'محمد', 'الفتح', 'الحجرات', 'ق', 'الذاريات', 'الطور', 'النجم', 'القمر', 'الرحمن', 'الواقعة', 'الحديد', 'المجادلة', 'الحشر', 'الممتحنة', 'الصف', 'الجمعة', 'المنافقون', 'التغابن', 'الطلاق', 'التحريم', 'الملك', 'القلم', 'الحاقة', 'المعارج', 'نوح', 'الجن', 'المزمل', 'المدثر', 'القيامة', 'الإنسان', 'المرسلات', 'النبأ', 'النازعات', 'عبس', 'التكوير', 'الانفطار', 'المطففين', 'الانشقاق', 'البروج', 'الطارق', 'الأعلى', 'الغاشية', 'الفجر', 'البلد', 'الشمس', 'الليل', 'الضحى', 'الشرح', 'التين', 'العلق', 'القدر', 'البينة', 'الزلزلة', 'العاديات', 'القارعة', 'التكاثر', 'العصر', 'الهمزة', 'الفيل', 'قريش', 'الماعون', 'الكوثر', 'الكافرون', 'النصر', 'المسد', 'الإخلاص', 'الفلق', 'الناس'];
  // نص آيات من المصحف لإدراجه في مهمة: «# سورة …» ثم آية في كل سطر (بلا علامات الضبط الصغيرة التي لا تعرضها الخطوط)
  async function passageText(surah, from, to) {
    const Q = await quran(), ayat = Q[surah - 1];
    from = Math.max(1, Math.min(from, ayat.length)); to = Math.max(from, Math.min(to, ayat.length));
    return ['# سورة ' + SURAHS[surah - 1], ...ayat.slice(from - 1, to).map((t) => t.replace(/[\u06D6-\u06ED]/g, '').replace(/\s+/g, ' ').trim())].join('\n');
  }
  const ayahCount = async (surah) => (await quran())[surah - 1].length;

  // ---------- المحرك ----------
  let engP = null, mod = null, onProg = null;
  function engine(onProgress) {
    onProg = onProgress || null;
    if (!engP) {
      engP = (async () => {
        mod = await import(BASE + 'tilawa-web.mjs');
        return mod.createTilawa({ tier: 'lite', onProgress: (p) => onProg && onProg(p) });
      })();
      engP.catch(() => { engP = null; });
    }
    return engP;
  }
  const ready = () => !!(mod && engP);

  // ---------- جلسة التسميع ----------
  // الكلمات مربعات مخفية (class tw)، تظهر بإضافة on، وتُلوَّن بـ warn (مشتبه) و bad (خطأ مؤكد)
  function paint(el, list) {
    const { h } = CK;
    const spans = list.map((w) => h('span', { class: 'tw' }, w.text));
    el.replaceChildren(...spans.flatMap((s, i) => (i && list[i].ayah !== list[i - 1].ayah ? [h('span', { class: 'tw-ayah' }, '•'), s] : [s])));
    return spans;
  }
  const ERR = { wrong_word: 'كلمة خاطئة', omitted_word: 'كلمة ناقصة', added_word: 'كلمة زائدة قبلها', skipped_passage: 'تُرك مقطع من هنا' };
  const MAX_SEC = 600;
  // يجب استدعاؤها مباشرة داخل حدث الضغط (سفاري يشترط ذلك لفتح الميكروفون)
  // ui: { wordsEl: عنصر الكلمات، onEnd({pass, mistakes, blob, reached}), onAbort(err) }
  function reciter(tilawa, ref, list, ui) {
    const pos = new Map(list.map((w, i) => [w.ayah + ':' + w.word, i]));
    const at = (r) => (r && r.surah === ref.surah ? pos.get(r.ayah + ':' + r.word) : undefined);
    const spans = paint(ui.wordsEl, list);
    let reached = -1;
    const reveal = (i) => { for (let k = reached + 1; k <= i; k++) spans[k].classList.add('on'); reached = Math.max(reached, i); };

    const prepared = mod.prepareMicrophone();
    const session = tilawa.startMemorization({ surah: ref.surah, fromAyah: ref.fromAyah, toAyah: ref.toAyah }, { confirm: { after: 'next-word' } });
    session.subscribe((e) => {
      if (e.type === 'position' && e.state === 'locked' && e.observed[0]) {
        const i = at(e.observed[0].word);
        if (i !== undefined) reveal(i);
      } else if (e.type === 'checker') {
        const i = at(e.location);
        if (i === undefined) return;
        const s = spans[i];
        s.classList.remove('warn', 'bad');
        if (e.state === 'suspected') s.classList.add('warn');
        if (e.state === 'confirmed') s.classList.add('bad', 'on');
      }
    });

    let rec = null; const chunks = [];
    try {
      const mime = ['audio/webm;codecs=opus', 'audio/mp4', 'audio/webm'].find((x) => window.MediaRecorder && MediaRecorder.isTypeSupported(x));
      rec = new MediaRecorder(prepared.stream, mime ? { mimeType: mime } : undefined);
      rec.ondataavailable = (e) => e.data.size && chunks.push(e.data);
      rec.start(500);
    } catch { rec = null; } // بلا تسجيل: يبقى التصحيح، ويتعذر الاعتراض بالصوت فقط

    let mic = null, done = false, t0 = Date.now();
    const stopRec = () => new Promise((res) => {
      if (!rec || rec.state === 'inactive') return res(chunks.length ? new Blob(chunks, { type: rec?.mimeType || 'audio/webm' }) : null);
      const fin = () => { clearTimeout(g); res(new Blob(chunks, { type: rec.mimeType || 'audio/webm' })); };
      const g = setTimeout(fin, 1500);
      rec.onstop = fin;
      try { rec.stop(); } catch { fin(); }
    });
    const untrack = CK.trackRec({ cancel: () => cancel() });
    const timer = setInterval(() => {
      if (!ui.wordsEl.isConnected) return cancel();
      if (Date.now() - t0 > MAX_SEC * 1000) finish();
      ui.onTick && ui.onTick(Math.round((Date.now() - t0) / 1000));
    }, 500);
    const cleanup = () => { clearInterval(timer); untrack(); };
    async function finish() {
      if (done) return; done = true; cleanup();
      const blob = await stopRec();
      try { if (mic) await mic.stop(); else await session.end(); } catch { /* */ }
      const mistakes = session.mistakes().map((e) => ({ cls: e.errorClass, ayah: e.location.ayah, word: e.location.word, text: list[at(e.location)]?.text || '' }));
      const full = reached >= list.length - 1;
      session.dispose();
      ui.onEnd({ pass: full && !mistakes.length, full, mistakes, blob });
    }
    function cancel() {
      if (done) return; done = true; cleanup();
      try { rec && rec.state !== 'inactive' && rec.stop(); } catch { /* */ }
      if (mic) mic.stop().catch(() => {}); else { prepared.release(); }
      session.dispose();
      ui.onAbort && ui.onAbort();
    }
    tilawa.listen(session, { prepared }).then((m) => { mic = m; if (done) m.stop().catch(() => {}); },
      (err) => { if (!done) { done = true; cleanup(); try { rec && rec.stop(); } catch { /* */ } try { prepared.release(); } catch { /* */ } session.dispose(); ui.onAbort && ui.onAbort(err); } });
    return { finish, cancel };
  }

  return { match, coverage, words, engine, ready, reciter, paint, ERR, skel, SURAHS, passageText, ayahCount };
})();
