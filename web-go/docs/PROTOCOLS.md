# 已确认协议（本地存档）

> 本协议清单是本机维护用的**事实记录**：来源 = 参考项目源码逐行核对 + 本机实测 + 记忆中已确认的结论。
> 每次改动协议实现，同步更新本文（标注日期/来源）。实现代码见 `internal/platform/*.go`。

---

## 0. 来源与可信度

| 来源 | 位置 | 用途 |
|---|---|---|
| chaoxing 参考源码 | `D:\Docker\git clone\coursehub\app\backend\platforms\chaoxing\api\{base,decode,cipher,config}.py` | 学习通协议**主依据**（base.py 1691 行，逐行核对） |
| chaoxing exe 字节码 | `D:\Docker\git clone\chaoxing\{main,bytecode,uid,decode*}_dump.txt` | 与源码交叉验证（ThreadPoolExecutor(5)、get_enc、video_progress_log） |
| 记忆（实测结论） | 知识库「大肥鱼的记忆」 | 「学习通不建议倍速但可多线程」「智慧树不建议多线程但可倍速」；学习通刷课实测 8/9 章节通过 |
| 本机实现 | `internal/platform/chaoxing.go` | Go 移植 |

---

## 1. 学习通（chaoxing）— 登录

### 1.1 账密登录
```
POST https://passport2.chaoxing.com/fanyalogin
Headers: gc.HEADERS（Chrome/118 UA + sec-ch-ua）
Body (form):
  fid=-1
  uname=<AES(username)>       # AES-128-CBC, key=iv="u2oh6Vu^HWe4_AES", PKCS7, Base64
  password=<AES(password)>
  refer=https%3A%2F%2Fi.chaoxing.com   # 已编码一次的固定串
  t=true
  forbidotherlogin=0
  validate=
  doubleFactorLogin=0
  independentId=0
判定: resp.json()["status"] == true；失败取 ["msg2"]
```
加密实现见 `cipher.py:AESCipher` == `chaoxing.go:aesEncrypt`。

### 1.2 二维码登录
```
1) GET  https://passport2.chaoxing.com/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com
        → 从 HTML 取 hidden <input> 的 uuid、enc（value 在 id 前）
2) GET  https://passport2.chaoxing.com/createqr?uuid=<uuid>&fid=-1    → PNG 图片字节
3) POST https://passport2.chaoxing.com/getauthstatus/v2  每 3s，最多 50 次
        form: enc=<enc>&uuid=<uuid>&doubleFactorLogin=0&forbidotherlogin=0
        status=true / data.status=true → 成功（data.url 跳转，双因子含 twoFactorLoginPCUrl）
        type=4 已扫码待确认；type=6 取消；type=7 出错(mes)；type=2 失效
4) POST https://passport2.chaoxing.com/refreshQRCode → 新 {enc,uuid}，重做 2
```
Go 实现：`StartCxQR/runCXQR`（轮询会话上限 32、10 分钟过期）。

### 1.3 登录态校验 / 用户名
```
POST https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata
     data: courseType=1&courseFolderId=0&query=&superstarClass=0
有效: status==200 且响应不含 passport2.chaoxing.com / login
GET  https://passport2.chaoxing.com/mooc/accountManage
     正则 id="messageName"\s+value="([^"]*)" 取真实姓名
```

---

## 2. 学习通 — 课程 / 章节 / 任务点

```
课程列表   POST https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata
           form: courseType=1&courseFolderId=0&query=&superstarClass=0
           Referer: .../visit/interaction?moocDomain=https://mooc1-1.chaoxing.com/mooc-ans
课程文件夹 GET  https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction
           → 解析 file-list 的 li[fileid]，逐文件夹再 POST courselistdata（courseFolderId=<fid>）
章节列表   GET  https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid&clazzid&cpi&ut=s
任务卡     GET  https://mooc1.chaoxing.com/mooc-ans/knowledge/cards
           params: clazzid, courseid, knowledgeid, ut=s, cpi,
                   v=2025-0424-1038-3, mooc2=1, num=0..6
           → 页面含「章节未开放」→ notOpen=true（直接返回，省请求）
           → 去空格后正则 mArg=\{(.*?)\}; → JSON
             .defaults → job_info{ktoken,mtEnc,reportTimeInterval=60,defenc,cardid,cpi,qnenc,knowledgeid}
             .attachments[] → 未通过(isPassed=false)的任务：
               job 为空 → read 任务
               otherInfo 按 '&' 切第一段
               type=video→{jobid,name,otherinfo,mid,objectid,aid,playTime,rt,attDuration,attDurationEnc,videoFaceCaptureEnc}
               type=document→文档；type=workid→章节检测
```

---

## 3. 学习通 — 刷课（视频上报，核心）

### 3.1 取视频元数据
```
GET https://mooc1.chaoxing.com/ananas/status/<objectid>?k=<fid>&flag=normal
Headers: VIDEO_HEADERS（Referer=.../ananas/modules/video/index.html?v=2025-0725-1842）
         AUDIO_HEADERS（Referer=.../ananas/modules/audio/index_new.html?v=2025-0725-1842）
返回 status=success → dtoken、duration、crc、key、playTime（play_time = int(job.playTime)//1000）
```

### 3.2 进度上报（最关键）
```
GET https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/<cpi>/<dtoken>
params（全部）:
  clazzId         = course.clazzId
  playingTime     = 当前进度（秒）
  duration        = 视频总时长
  clipTime        = "0_<duration>"
  objectId        = job.objectid
  otherInfo       = job.otherinfo
  courseId        = course.courseId
  jobid           = job.jobid
  userid          = get_uid()（_uid → UID）
  isdrag          = 4（首次探测）/ 3（循环）
  view            = pc
  enc             = md5([clazzId][userid][jobid][objectId][playingTime*1000][d_yHJ!$pdA~5][duration*1000][0_duration])
  dtype           = "Video" / "Audio"
  rt              = job.rt → otherinfo 正则 -rt_([1d])（d→0.9,1→1）→ 缺省轮询 0.9/1
  _t              = 毫秒时间戳
可选附加（有值才带）: videoFaceCaptureEnc, attDuration, attDurationEnc
限速: video_log_limiter 2s 一次（防验证码）
响应: status 200 且 json["isPassed"]==true → 完成
      403 / 含「验证码」/「validate」 → 触发验证码处理 → 重试
```

### 3.3 播放循环（对齐 base.py:883-991）
```
1. 首次探测：发一次 playingTime=duration, isdrag=4；isPassed → 完成返回
2. 未通过进循环（while not passed）：
   - 每 30~90 秒（随机）或 play_time==duration 时上报一次（isdrag=3）
     · 403：刷新会话（重载 cookie → 重拉 ananas/status 换 dtoken，最多 2 次）；失败 → ERROR/FORBIDDEN
     · 非 200 且未通过 → ERROR
   - dt = 真实经过秒数 × speed；play_time = min(duration, play_time+dt)
   - sleep(THRESHOLD=1s)
3. Video 失败自动回退 Audio（换 AUDIO_HEADERS，dtype=Audio）
```

### 3.4 其他任务点
```
文档   GET https://mooc1.chaoxing.com/ananas/job/document?jobid&knowledgeid(nodeId_(.*?)-)
           &courseid&clazzid&jtoken&_dc=<毫秒时间戳>
阅读   GET https://mooc1.chaoxing.com/ananas/job/readv2?jobid&knowledgeid(job_info.knowledgeid)
           &jtoken&courseid&clazzid        → 200 + json.msg
空页面 GET https://mooc1.chaoxing.com/mooc-ans/mycourse/studentstudyAjax
           params: courseId,clazzid,chapterId,cpi,verificationcode="",mooc2=1,microTopicId=0,editorPreview=0
监控心跳 GET https://detect.chaoxing.com/api/monitor （JSONP，非关键，Go 版未实现）
```

---

## 4. 学习通 — 章节检测答题（题库提交）

```
1) 取题目（重试 3 次，间隔 1s；「教师未创建完成该测验」→ 跳过）:
   GET https://mooc1.chaoxing.com/mooc-ans/api/work
   params: api=1, workId=<jobid去掉"work-">, jobid, originJobId=jobid,
           needRedirect=true, skipHeader=true, knowledgeid, ktoken, cpi,
           ut=s, clazzId, type="", enc, mooc2=1, courseid
   → decode_questions_info 解析（含字体反混淆 cxsecret_font.py）

2) 题库查答案: tiku.query_all(questions)（言溪/LIKE/TikuAdapter/AI/硅基流动）
   覆盖率 cover_rate = 找到答案数/总题数；未达阈值 pyFlag="1"（只保存不提交）
   答案构造: single=选项字母；multiple=排序去重字母串；judgement=true/false；completion=文本

3) 提交（注意是 addStudentWorkNew，不是 submitWork）:
   POST https://mooc1.chaoxing.com/mooc-ans/work/addStudentWorkNew
   Content-Type: application/x-www-form-urlencoded; charset=UTF-8
   X-Requested-With: XMLHttpRequest
   Origin/Referer: https://mooc1.chaoxing.com
   data: 题目页表单原样字段 + answer<id>=<答案> + answertype<id>=<题型> + pyFlag
         pyFlag="" 提交 / "1" 仅保存
   判定: res.json()["status"] == true

4) 提交后查成绩 → 未全对则带错误反馈重做（可选 work_redo_enabled）
```

> **Go 实现现状**：`submitCxWorkByBank` 用的是简化接口（`getWork` + `submitWork`）。
> 完整链路（字体反混淆 `cxsecret_font.py`、验证码 `captcha.py`、错误反馈重做 `_check_work_result`）
> 在参考项目 `answer.py`(1655行) 与 `base.py:1025-1312`，若要完全对齐需移植。

---

## 5. 智慧树（zhs）

```
登录态: passport CAS 换票 → studyh5/zhihuishu.com 种 SESSION
视频列表: POST https://studyh5.zhihuishu.com/gateway/t/v1/learning/videolist
          {"recruitAndCourseId": rac}
预学习令牌: POST .../gateway/t/v1/learning/prelearningNote
           → studiedLessonDto.id → base64；studyTotalTime → serverTime
进度上报: POST .../gateway/t/v1/learning/saveDatabaseIntervalTimeV2
          ewssw（WatchPoint）+ sdsew（NewEvEncode("zzpttjd")）+ zwsds（token）
          口径: 播到 videoSec*0.91，每 5s 一跳、每 30s 窗口上报
          错误码: -10 多窗口→刷 token 重试；-12 验证码；-9 时长上限
作业: examSso(CAS) → getStudentHomework → exam_key 加密 → 题库答题 → saveStudentAnswer → submit
题库: enncy API（tk.enncy.cn），缓存 question-bank.json
```
> 记忆结论（2026-11-24）：**智慧树不建议多线程但可倍速**；学习通相反（不建议倍速但可多线程）。Go 实现据此：智慧树单线程 + 倍速，学习通 5 线程 + speed=1。

---

## 6. 智慧职教（icve）

- 登录：`token` 导入（`POST /api/login/icve/token`），存 `state/session.json` 或 `mooc_token.json`。
- 课程/刷课实现见 `internal/platform/icve.go`。协议未在本轮重新逐行核对，需要时以该文件与抓包为准。

---

## 7. 变更记录

| 日期 | 变更 | 来源 |
|---|---|---|
| 2026-12-09 | 学习通视频上报改为与 chaoxing 源码一致：首次探测 isdrag=4 单次、循环 isdrag=3、enc 动态签、rt 三段逻辑、403 刷新 dtoken、Video→Audio 回退、THRESHOLD=1s、AUDIO_HEADERS 修正 | `base.py:684-991` + `config.py` |
| 2026-12-09 | 任务点解析对齐 `_process_attachment_cards`（job 空走 read、otherInfo 截断、notOpen、job_info.defaults） | `decode.py` + `base.py:640-682` |
| 2026-12-09 | 章节并发 5 线程 + 限速 0-200ms + 重试队列（worker_thread） | `main_dump.txt` + 记忆结论 |
