// spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap"

/** SVG geometry for an inline scannable pass barcode. */
export interface BarcodeDrawing {
  readonly path: string;
  readonly width: number;
  readonly height: number;
}

/** ISO/IEC 15417 Code 128 bar/space width patterns for codes 0..106 (each pattern sums to 11 modules; Stop=106 sums to 13). */
const CODE128_PATTERNS: readonly string[] = [
  "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
  "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
  "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
  "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
  "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
  "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
  "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
  "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
  "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
  "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
  "114131", "311141", "411131", "211412", "211214", "211232", "2331112",
];

/** Encodes printable ASCII text as an ISO/IEC 15417 Code 128B linear barcode with 10-module quiet zones. */
export function encodeCode128(value: string): BarcodeDrawing | undefined {
  if (value.length === 0 || value.length > 128) return undefined;
  const codes: number[] = [104];
  let checksum = 104;
  for (let i = 0; i < value.length; i += 1) {
    const ascii = value.charCodeAt(i);
    if (ascii < 32 || ascii > 126) return undefined;
    const code = ascii - 32;
    codes.push(code);
    checksum += code * (i + 1);
  }
  codes.push(checksum % 103);
  codes.push(106);

  const quiet = 10;
  const height = 64;
  let x = quiet;
  const segments: string[] = [];
  for (const code of codes) {
    const pattern = CODE128_PATTERNS[code];
    if (!pattern) return undefined;
    for (let j = 0; j < pattern.length; j += 1) {
      const width = pattern.charCodeAt(j) - 48;
      if (j % 2 === 0) segments.push(`M${x} 4h${width}v${height - 8}h-${width}z`);
      x += width;
    }
  }
  return { path: segments.join(""), width: x + quiet, height };
}

/** `value` as `width` binary digits. */
const binary = (value: number, width: number) => value.toString(2).padStart(width, "0");

/** Rows of modules, `1` dark and `0` light, drawn `rowHeight` tall inside a quiet zone. */
function drawingOf(rows: readonly string[], rowHeight: number, quiet: number): BarcodeDrawing {
  const path = rows.map((row, r) => [...row.matchAll(/1+/g)]
    .map((run) => `M${quiet + run.index} ${quiet + r * rowHeight}h${run[0].length}v${rowHeight}h-${run[0].length}z`).join("")).join("");
  return { path, width: (rows[0]?.length ?? 0) + quiet * 2, height: rows.length * rowHeight + quiet * 2 };
}

/** The bytes of a 2D symbol: ISO/IEC 8859-1, which a scanner assumes, or UTF-8 for other text, which the symbol names. */
function payloadOf(value: string): { readonly bytes: readonly number[]; readonly utf8: boolean } {
  const points = [...value].map((char) => char.codePointAt(0) ?? 0);
  return points.every((point) => point <= 0xff) ? { bytes: points, utf8: false } : { bytes: [...new TextEncoder().encode(value)], utf8: true };
}

/** The finite field a symbology's Reed-Solomon check words are computed in. */
interface Field {
  readonly root: number;
  readonly minus: (a: number, b: number) => number;
  readonly times: (a: number, b: number) => number;
}

/** The `count` Reed-Solomon check words that follow `data`. */
function checkWords(data: readonly number[], count: number, { root, minus, times }: Field): number[] {
  let generator = [1];
  let power = 1;
  for (let i = 0; i < count; i += 1) {
    power = times(power, root);
    const zero = power;
    generator = [...generator, 0].map((term, j) => minus(term, times(generator[j - 1] ?? 0, zero)));
  }
  let rest = Array.from({ length: count }, () => 0);
  for (const word of data) {
    const lead = minus(word, minus(0, rest[0] ?? 0));
    rest = rest.map((_, j) => minus(rest[j + 1] ?? 0, times(lead, generator[j + 1] ?? 0)));
  }
  return rest.map((word) => minus(0, word));
}

/** ISO/IEC 15438 PDF417 symbol characters 0..928 of clusters 0, 3 and 6: of each one's 17 modules, the 15 between its first, always dark, and its last, always light, as three base-32 digits. */
const PDF417_CLUSTERS: readonly string[] = [
  "qn0tbouluqjgt9sukvl30qhol1ga10l0oa0gln0qrotduljgqpstcvb30lhob1gbn0lroqtubjglpsqsvbholoubroltubpslsvbtuuntqbgt5suivkj0q9ot4ukhgq8s910kgoq8e90gkgc908krgqdst6v9j0kpoqcu9hgkosqcf9gokoe9rgktsqev9poksu9osksf9tskuv9su9sfkb0q5ot2uk9gq4st2f8h0k8oq4e8ggk8c8g88g48r0kdoq6u8pgkcsq6f8ookce8oc8o68tokeu8sskef8se8uuk5gq2st1f890k4oq2e88gk4cq27888k46884k438dgk6sq3f8cok6e8cck678c68c3k7f8e7850k2oq1e84gk2cq17848k26844k2384286o86c86682gq0nk16k13821pbgslsuavij0p9oskuihgp8sskf510igo50girgpdssmv5j0ipopcu5hgios5go5gc5rgitspev5poisu5os5oe5tsiuv5su5uvrb0tlouqur9gtksuqfmh0r8otkemggr8ctk7mg8r86ib0p5osiumr0i9gp4ssifmpgrcstmfdh04ggi8cp47dggmocdg84r0idop6udr04pgicsp6fdpgmssrefdoo4ocdoc4toieudto4ssiefdssmufdse4uuduu4ufdufr5gtisupfm90r4otiem8gr4cti7m88r46m84m82i5gp2sshfmdgi4op2ecp048gr6ep27cog488i46co8mc6i434824dgi6sp3fctg4coi6ecsomeei67csc4c64c34esi7fcus4eecue4e7cu7cvfm50r2othem4gr2cth7m48r26m44r23m42m41450i2op1ecd044gi2cp17ccgm6cr37cc8444i23cc4m63cc246oi3eceo46ci37cecm77ce6463ce3cfecf7m2gr1ctgnm28r16m24r13m22m2142gi1cp0nc6g428i16c68m36i13c64422c6242143cc7cc76c73r0mr0jm11i0m414c34c32c31hb0olosauh9goks2h0h8ooke2ggh8c2g82g42r0hdoomu2pghcsomf2oohce2oc2o62toheu2sshef2se2uu2ufplgsqsudfj90pkosqej8gpkcsq7j88pk6j84pk3h5goiss9fjdgh4ooie6p028gpmeoi76ogjcch466o82846o42dgh6sojf6tg2copnf6sojeeh676sc2c66s62esh7f6us2ee6ue2e72ff6vfrl0tqouterkgtqcut7rk8tq6rk4tq3rk2j50piospend0j4gtresp7ncgrmctr7nc8j44pi3nc4rm3j41250h2oohe6d024gh2coh7et06cgj6cpj7esgnecrn7h23es86c4j63es424126oh3e6eo26ch37euo6ecj77eucnf72636e327e6fe277eve6f7rigtpcusnri8tp6ri4tp3ri2ri1j2gphcsonn6gj28tpnn68rj6ph3n64j22n62j21n6122gh1cogn66g228h16eeg668j36h13ee8n76222ee466222166123ch1n67c236efc676233ef667323nefnrh8tomrh4tojrh2rh1j18pgmn38j14pgjn34rhjn32j11n31218h0m638214h0je78634j1je74n3j211e72631e7163me7me7jtobrghpgbj0ij0h20k61ke3k20h61hglg190gko18ggkcoa7188gk6184gk31dggmsobf1cogme1ccgm71c61c31esgnf1ee1e71ffhl0oqosdehkgoqchk8oq6hk4oq3hk2150gioo9e3d014goreo973cghmcor73c8144gi33c4hm314116ogje3eo16cgj73echn73e616317e3fe1773f7pqgstcuenpq8st6pq4st3pq2pq1higopcjmghi8op6jm8pr6op3jm4hi2jm2hi1jm112gghc36g128opn7eg368hj6gh37e8jn61227e436212136113cghn37c1367fc3761337f637313n37n7fntt8uumtt4uujtt2tt1pp8ssmrr8ttmssjrr4ttjrr2pp1rr1hh8oomjj8hh4oojnn8jj4ppjnn4rrjhh1nn2jj1nn1118ggm338114ggj778334hhjff8774jjj111ff4nnj331ff211m33m11j77m33jffm77jffjtskuubtsitshpokssbrpktsrrpipohrphhgkoobjhkhginjkjhihghnjijhhnjh10kggb31khgr73k31i10hf7k73i31hf7i73hf7h31rf7rts9roqropjgqnhqnhp30q71qf3qf3p0l00kggac0k80k40k20mo0mc0m60m30ne0n7gqggq8od6gq4od3gq2gq10igg9c1mggrcg961m8gr61m4gr31m20i11m10jcg9n1ncgrn1n60j31n30jn1nnot8ot4ot2ot1gp8hr8otmocjhr4otjhr2gp1hr10h81j80h4g8j3n81j40h23n41j20h13n21j10hm1jm0hj3nm1jj3njsuksuisuhoskptksurptioshpthgokocbhpkosrjrkhpigohjrihphjrh0gkg8b1hkgor3jk1hi0gh7nk3ji1hh7ni3jh0gr1hr3jr7nruvauv9suatuqsu9tuposapsqos9rtqpsprtpgoahoqgo9jpqhopnrq",
  "ulgvast90ukovaet8gukcva7t88uk6t84uk3t82tdgumsvbfqp0tcoumeqogtccum7qo8tc6qo4tc3qo2qtgtesunflp0qsoteelogqscte7lo8qs6lo4qs3lo2ltgqustffbp0lsoqueboglscqu7bo8ls6bo4ls3btglusqvfbsoluebsclu7bs6buslvfbuebu7t50uiov9et4guicv97t48ui6t44ui3t42t41qd0t6oujeqcgt6cuj7qc8t66qc4t63qc2qc1kt0qeot7eksgqect77ks8qe6ks4qe3ks2ks19t0kuoqfe9sgkucqf79s8ku69s4ku39s29uokve9uckv79u69u39ve9v7t2guhcv8nt28uh6t24uh3t22t21q6gt3cuhnq68t36q64t33q62q61kegq7ct3nke8q76ke4q73ke2ke18ugkfcq7n8u8kf68u4kf38u28u18vckfn8v68v38vnt18ugmt14ugjt12t11q38t1mq34t1jq32q31k78q3mk74q3jk72k718f8k7m8f4k7j8f28f18fm8fjt0kugbt0it0hq1kt0rq1iq1hk3kq1rk3ik3h87kk3r87i87ht0at09q0qq0pk1qk1psl0uaov5eskguacv57sk8ua6sk4ua3sk2sk1pd0smoubepcgsmcub7pc8sm6pc4sm3pc2pc1it0peosneisgpecsn7is8pe6is4pe3is2is15t0iuopfe5sgiucpf75s8iu65s4iu35s25uoive5uciv75u65u35ve5v7uqgvdcdfouq8vd6d7suq4vd3d3uuq2uq1sigu9cv4ntmgsi8vdntm8ur6u93tm4si2tm2si1tm1p6gsjcu9nregp68sj6re8tn6sj3re4p62re2p61re1iegp7csjnmugie8p76mu8rf6p73mu4ie2mu2ie1mu14ugifcp7ndug4u8if6du8mv6if3du44u2du24u14vcifndvc4v6dv64v3dv34vnup8vcmcnsup4vcjcjuup2chvup1sh8u8mtj8sh4u8jtj4upjtj2sh1tj1p38shmr78p34shjr74tjjr72p31r71i78p3mmf8i74p3jmf4r7jmf2i71mf14f8i7mcv84f4i7jcv4mfjcv24f1cv14fmcvm4fjcvjuokvcbcbuuoic9vuohsgku8bthkuorthisghthhp1ksgrr3kp1ir3ip1hr3hi3kp1rm7kr3rm7ii3hm7h47ki3rcfk47icfi47hcfh47rcfruoac5vuo9sgatgqsg9tgpp0qr1qp0pr1pi1qm3qi1pm3p43qc7q43pc7puo5sg5tgdp0dr0ti0tm1tsagu5cv2nsa8u56sa4u53sa2sa1omgsbcu5nom8sb6om4sb3om2om1hegoncsbnhe8on6he4on3he2he12ughfconn2u8hf62u4hf32u22u12vchfn2v62v32vnud8v6m6nsud4v6j6juud26hvud1s98u4msr8s94u4jsr4udjsr2s91sr1oj8s9mpn8oj4s9jpn4srjpn2oj1pn1h78ojmjf8h74ojjjf4pnjjf2h71jf12f8h7m6v82f4h7j6v4jfj6v22f16v12fm6vm2fj6vjvekenonbuveiejsn9vvehehuegvuckv6b6buutkvereru69vutiuchepvuths8ku4bspks8itrkutrs8htrisphtrhohks8rpjkohirnkpjiohhrnipjhrnhh3kohrj7kh3infkj7ih3hnfij7hnfh27kh3r6fk27ievk6fi27hevi6fhevh27r6frveaebsn5vve9e9ue8vuca65vusquc9edvusps8asoqs89tpqsoptppogqphqogprjqphprjph1qj3qh1pn7qj3pn7p23q67q23pefq67pefpve5e5ue4vuc5usds85sodtotogdpgtrhth0tj1tn3t21t63te7te2vs58u2ms54u2js52s51ob8s5mob4s5job2ob1gn8obmgn4objgn2gn11f8gnm1f4gnj1f21f11fm1fju6kv3b3buu6i39vu6hs4ku2bsdks4isdis4hsdho9ks4rorko9iorio9horhgjko9rhnkgjihnigjhhnh17kgjr3fk17i3fi17h3fh17r3frv7a7bsjlvv7979u78vu6a35vuequ697dvueps4ascqs49stqscpstpo8qopqo8pprqoppprpghqhjqghpjnqhjpjnp13q37q13p7fq37p7fpfbonluf9snkvf8uf8fv7575uvfdfdu74vfcvu65ueduuts45scdsstttto8dootpptrrtggthhtjjtnnt11t33t77tf5snivf4uf4f72vf6vf2uf2ff1fs2ks2is2ho5ks2ro5io5hgbko5rgbigbh0nkgbr0ni0nh0nru3a1lvu39s2as6qs29s6po4qodqo4podpg9qgrqg9pgrp0jq1nq0jp1npv3l3lu3kvu35u7ds25s6dseto4doctottg8tgpthrt0ht1jt3nt7lsjqv7ku7kf3iv7mvflonqufksnqffkefk77iufmu7iffmffisnpffiefi77hffjffhefh7fgno2qo2pg5qg5p0bq0bps3do2do6tg4tgdt09t0rt1qv3qu3qf7qsjtf7qe7q73pf7rffqontefqcnt7fq6fq37pefre7p7fr7fpcnsnfp6fp37onfpnfomfoj1tf3te3t77tcjun7t67t33sn7tn7sm7sj",
  "lfgqnsaf0l7oqjua7gl3sqhva3ol1ua1svb8bfglnsvb4b7oljuvb2b3slhvvb1b1uun8vbmbnsun4vbjbjuun2bhvun1tf8unmtf4unjtf2tf1qv8tfmqv4tfjqv2qv1lv8qvmlv4qvjlv29f0knoqbu97gkjsq9v93okhu91skgv90uv9k9nokruv9i9jskpvv9h9hu9gvujkv9r9ruuji9pvujht7kujrt7it7hqfkt7rqfiqfhkvkqfrkvikvh8ngkbsq5v8jok9u8hsk8v8gu8gfv8q8rskdvv8p8pu8ovuhq8tvuhpt3qt3pq7qq7pkfqkfp8bok5u89sk4v88u88fv8d8du8cvugtt1tq3t85sk2v84u84f86v82u82f5f0inopbu57gijsp9v53oihu51sigv50uv5k5noiruv5i5jsipvv5h5hu5gvubkv5r5ruubi5pvubhsnkubrsnisnhpfksnrpfipfhivkpfriviivhmngrbstlvd70mjor9ud3gmhsr8vd1omgud0smgfd0e4ngibsp5vdng4joi9udjompui8vdhs4gudgu4gfdgfv4q4rsidvvdqv4pdrs4puvdpdpu4ovdovu9q4tvurqu9pdtvurpsjqtnqsjptnpp7qrfqp7prfpifqifpcn0mbor5ucjgm9sr4vchom8ucgsm8fcgecg74boi5ucro49si4vcpsmcvcou48fcofv4d4duvctctu4cvcsvu8tuptshttjtp3tr7ti7tcbgm5sr2vc9om4uc8sm4fc8ec8745si2vcds44uccu44fccf46vcevc5om2uc4sm2fc4ec4742uc6u42fc6fc2sm1fc2ec2741fc3fc1ec172nghbsolv2joh9u2hsh8v2gu2gfv2q2rshdvv2p2pu2ovu5q2tvu5psbqsbponqonphfqhfp6n0jboplu6jgj9spkv6hoj8u6gsj8f6ge6g72boh5u6ro29sh4v6psjcv6ou28f6ofv2d2duv6t6tu2cv6svu4tudts9tsrtojtpnth7tnbgrlstqvej0n9orkuehgn8srkfegon8eegcn87eg66bgj5spiverg69oj4ueponcuj4feos68eeoe687eo725sh2v6ds24uets6cu24fesu6cfesf26v6eveuveb0n5oriue9gn4srife8on4ee8cn47e86e8365oj2uedo64sj2fecsn6fece647ec722u66u22feeu66feefe5gn2srhfe4on2ee4cn27e46e4362sj1fe6s62ee6e627e6721f63fe7fe2on1ee2cn17e26e2361ee3e617e37e1cn0ne16e1360ne1ne0me0j1boglu19sgkv18u18f1du1cvu2ts5tobtgnt3bghlsoqv39ohku38shkf38e38715sgiv3ds14u3cu14f3cf16v3ev7b0jlopqu79gjkspqf78ojke78cjk778678335ohiu7do34shif7cs34e7ce3477c712u36u12f7eu36f7efnlgrqsttff90nkorqef8gnkcrq7f88nk6f84nk3f8275gjisppffdg74ojiefconmeji7fcc746fc6743fc332shhf76s32efes76e327fee767fe711f33f77fffff50niorpef4gnicrp7f48ni6f44ni3f42f4172ojhef6o72cjh7f6cnj7f66723f6331e73e317f7e737f77f2gnhcronf28nh6f24nh3f22f2171cjgnf3c716f36713f3330n71nf3nf18ngmf14ngjf12f1170mf1m70jf1jf0kngbf0if0h70bf0r0lsgav0ku0kf0mv1logqu1ksgqf1ke1k70iu1mu0if1mf3lghqsotf3kohqe3kchq73k63k31isgpf3ms1ie3me1i73m70hf1jf3nf7l0jqopte7kgjqcpt77k8jq67k4jq37k27k13iohpe7mo3ichp77mcjr77m63i37m31he3je1h77ne3j77n7nqgrtctunnq8rt6nq4rt3nq2nq17igjpcpsnfmg7i8jp6fm8nr6jp3fm47i2fm27i1fm13hchon7jc3h6fnc7j63h3fn67j3fn31gn3hn7jnfnnnp8rsmnp4rsjnp2np17h8jomfj87h4jojfj4npjfj27h1fj13gm7hm3gjfjm7hjfjjnokrsbnoinoh7gkjobfhk7gifhi7ghfhh3gb7grfhrnoano97gafgq7g9fgp0au0af0qsgdf0qe0q709f0rf1qogte1qcgt71q61q30pe1re0p71r73qghtcoun3q8ht63q4ht33q23q11pcgsn3rchtn3r61p33r30on1pn3rnjt8pumjt4pujjt2jt13p8hsm7r8jtmhsj7r43p27r23p17r11om3pm1oj7rm3pj7rjruktvbruiruhjskpubntkjsintijshnth3okhsb7pk3oifrk7pi3ohfri7phfrh1ob3or7prfrrruaru9jsansqjs9nsp3oa7oq3o9fpq7opfppru5js5nsd3o57odfot0de0d70tcgen0t60t30cn0tn1t8gum1t4guj1t21t10sm1tm0sj1tjhukovbhuihuh1skgub3tkhur3ti1sh3th0sb1sr3trpvapv9huajuqhu9jup1sa3sq1s97tq3sp7tppv5hu5jud1s53sd7st0em0ej0ukgfb0ui0uh0eb0urgvagv90ua1uq0u91upovl",
];

const PDF417_START = binary(0x1fea8, 17);
const PDF417_STOP = binary(0x3fa29, 18);
const PDF417_PAD = 900;
const pdf417Field: Field = { root: 3, minus: (a, b) => (a - b + 929) % 929, times: (a, b) => (a * b) % 929 };

/** The codewords of `value` in PDF417's byte compaction: five for every six bytes, then one for each byte left. */
function pdf417Words(value: string): number[] {
  const { bytes, utf8 } = payloadOf(value);
  const grouped = bytes.length - (bytes.length % 6);
  const words = [...(utf8 ? [927, 26] : []), grouped === bytes.length ? 924 : 901];
  for (let i = 0; i < grouped; i += 6) {
    let six = bytes.slice(i, i + 6).reduce((sum, byte) => sum * 256 + byte, 0);
    const five: number[] = [];
    for (let j = 0; j < 5; j += 1) {
      five.unshift(six % 900);
      six = Math.floor(six / 900);
    }
    words.push(...five);
  }
  return [...words, ...bytes.slice(grouped)];
}

/** Encodes pass text as an ISO/IEC 15438 PDF417 symbol at least twice as wide as it is tall. */
export function encodePdf417(value: string): BarcodeDrawing | undefined {
  if (value === "") return undefined;
  const words = pdf417Words(value);
  const level = words.length <= 40 ? 2 : words.length <= 160 ? 3 : words.length <= 320 ? 4 : 5;
  const checks = 2 ** (level + 1);
  const rowHeight = 3;
  for (let cols = 1; cols <= 30; cols += 1) {
    const rows = Math.max(3, Math.ceil((words.length + 1 + checks) / cols));
    if (rows > 90 || rows * cols > 928 || cols * 17 + 69 < rows * rowHeight * 2) continue;
    const length = rows * cols - checks;
    const data = [length, ...words, ...Array.from({ length: length - 1 - words.length }, () => PDF417_PAD)];
    const all = [...data, ...checkWords(data, checks, pdf417Field)];
    const thirds = Math.floor((rows - 1) / 3);
    const levels = level * 3 + ((rows - 1) % 3);
    const sides = [[thirds, cols - 1], [levels, thirds], [cols - 1, levels]] as const;
    const modules = Array.from({ length: rows }, (_, r) => {
      const cluster = PDF417_CLUSTERS[r % 3] ?? "";
      const [left, right] = (sides[r % 3] ?? sides[0]).map((side) => Math.floor(r / 3) * 30 + side);
      const symbols = [left, ...all.slice(r * cols, (r + 1) * cols), right]
        .map((word = 0) => `1${binary(Number.parseInt(cluster.slice(word * 3, word * 3 + 3), 32), 15)}0`);
      return `${PDF417_START}${symbols.join("")}${PDF417_STOP}`;
    });
    return drawingOf(modules, rowHeight, 6);
  }
  return undefined;
}

/** The field of `2 ** width` elements that `modulus` reduces. */
const binaryField = (width: number, modulus: number): Field => ({
  root: 2,
  minus: (a, b) => a ^ b,
  times: (a, b) => {
    let product = 0;
    for (let bit = width - 1; bit >= 0; bit -= 1) {
      product <<= 1;
      if (product >> width) product ^= modulus;
      if ((b >> bit) & 1) product ^= a;
    }
    return product;
  },
});
const aztecModeField = binaryField(4, 0x13);
const aztecFields: Readonly<Record<number, Field>> = {
  6: binaryField(6, 0x43), 8: binaryField(8, 0x12d), 10: binaryField(10, 0x409), 12: binaryField(12, 0x1069),
};

/** Aztec's symbols from the smallest: compact ones of 1 to 4 layers, then full ones of 4 to 32. */
const aztecSizes = [
  ...[1, 2, 3, 4].map((layers) => ({ compact: true, layers })),
  ...Array.from({ length: 29 }, (_, i) => ({ compact: false, layers: i + 4 })),
];

/** `bits` cut into words of `width`, none of them all dark or all light. */
function stuffedWords(bits: string, width: number): number[] {
  const words: number[] = [];
  let at = 0;
  while (at < bits.length) {
    const head = bits.slice(at, at + width - 1).padEnd(width - 1, "1");
    const forced = !head.includes("0") ? "0" : !head.includes("1") ? "1" : undefined;
    words.push(Number.parseInt(head + (forced ?? bits[at + width - 1] ?? "1"), 2));
    at += forced === undefined ? width : width - 1;
  }
  return words;
}

/** Encodes pass text as an ISO/IEC 24778 Aztec symbol with a quarter of its words or more for error correction. */
export function encodeAztec(value: string): BarcodeDrawing | undefined {
  const { bytes, utf8 } = payloadOf(value);
  if (bytes.length === 0 || bytes.length > 2078) return undefined;
  const utf8Named = utf8 ? "000000000001001001000" : "";
  const counted = bytes.length <= 31 ? binary(bytes.length, 5) : `00000${binary(bytes.length - 31, 11)}`;
  const bits = `${utf8Named}11111${counted}${bytes.map((byte) => binary(byte, 8)).join("")}`;
  for (const { compact, layers } of aztecSizes) {
    const capacity = ((compact ? 88 : 112) + 16 * layers) * layers;
    const width = layers <= 2 ? 6 : layers <= 8 ? 8 : layers <= 22 ? 10 : 12;
    const total = Math.floor(capacity / width);
    const words = stuffedWords(bits, width);
    const field = aztecFields[width];
    if (field === undefined || words.length > total - Math.ceil(total / 4) - 3 || (compact && words.length > 64)) continue;
    const message = "0".repeat(capacity % width)
      + [...words, ...checkWords(words, total - words.length, field)].map((word) => binary(word, width)).join("");
    return aztecDrawing(compact, layers, message, aztecMode(compact, layers, words.length));
  }
  return undefined;
}

/** The mode message around the bullseye: the symbol's layers and data words, with their check words. */
function aztecMode(compact: boolean, layers: number, words: number): string {
  const said = compact ? binary(layers - 1, 2) + binary(words - 1, 6) : binary(layers - 1, 5) + binary(words - 1, 11);
  const nibbles = (said.match(/.{4}/g) ?? []).map((four) => Number.parseInt(four, 2));
  return [...nibbles, ...checkWords(nibbles, compact ? 5 : 6, aztecModeField)].map((nibble) => binary(nibble, 4)).join("");
}

/** The symbol's modules: the message in its layers from the outside in, the mode message, the bullseye with its corners, and a full symbol's reference grid. */
function aztecDrawing(compact: boolean, layers: number, message: string, mode: string): BarcodeDrawing {
  const base = (compact ? 11 : 14) + layers * 4;
  const half = base / 2;
  const size = compact ? base : base + 1 + 2 * Math.floor((half - 1) / 15);
  const center = Math.floor(size / 2);
  const dark = new Uint8Array(size * size);
  const set = (x: number, y: number) => { dark[y * size + x] = 1; };
  const around = (x: number, y: number) => { set(center + x, center + y); set(center - y, center + x); set(center - x, center - y); set(center + y, center - x); };

  const placed = (i: number) => {
    if (compact) return i;
    const away = i < half ? half - 1 - i : i - half;
    const offset = away + Math.floor(away / 15) + 1;
    return i < half ? center - offset : center + offset;
  };
  let start = 0;
  for (let layer = 0; layer < layers; layer += 1) {
    const side = (layers - layer) * 4 + (compact ? 9 : 12);
    for (let j = 0; j < side; j += 1) {
      for (let k = 0; k < 2; k += 1) {
        const [near, along] = [layer * 2 + k, layer * 2 + j];
        const [far, back] = [base - 1 - near, base - 1 - along];
        const at = start + j * 2 + k;
        if (message[at] === "1") set(placed(near), placed(along));
        if (message[at + side * 2] === "1") set(placed(along), placed(far));
        if (message[at + side * 4] === "1") set(placed(far), placed(back));
        if (message[at + side * 6] === "1") set(placed(back), placed(near));
      }
    }
    start += side * 8;
  }

  if (!compact) {
    for (let line = 0; line <= center; line += 16) {
      for (let k = 0; k <= center; k += 2) { around(line, k); around(line, -k); }
    }
  }
  const eye = compact ? 5 : 7;
  for (let ring = 0; ring < eye; ring += 2) for (let k = -ring; k <= ring; k += 1) around(k, ring);
  set(center - eye, center - eye);
  set(center - eye + 1, center - eye);
  set(center - eye, center - eye + 1);
  set(center + eye, center - eye);
  set(center + eye, center - eye + 1);
  set(center + eye, center + eye - 1);
  const quarter = mode.length / 4;
  for (let i = 0; i < quarter; i += 1) {
    const offset = compact ? center - 3 + i : center - 5 + i + Math.floor(i / 5);
    if (mode[i] === "1") set(offset, center - eye);
    if (mode[i + quarter] === "1") set(center + eye, offset);
    if (mode[quarter * 3 - 1 - i] === "1") set(offset, center + eye);
    if (mode[quarter * 4 - 1 - i] === "1") set(center - eye, offset);
  }
  return drawingOf(Array.from({ length: size }, (_, y) => dark.subarray(y * size, (y + 1) * size).join("")), 1, 2);
}
