lemma NotNativeSpeechOrControl(r: Route)
  requires |r.path| >= 11
  requires !(r.path[5] == "a"[0] && r.path[6] == "l"[0] && r.path[10] == "-"[0])
  requires !(r.path[5] == "a"[0] && r.path[6] == "s"[0])
  requires !(r.path[5] == "h"[0] && r.path[6] == "o"[0])
  ensures r !in nativeSpeechRoutes
  ensures r !in nativeControlRoutes
  ensures r !in nativeMessagesReviewRoutes
{
  assert nativeSpeechRoutes[0].path[5] == "a"[0] && nativeSpeechRoutes[0].path[6] == "l"[0] && nativeSpeechRoutes[0].path[10] == "-"[0];
  assert nativeSpeechRoutes[1].path[5] == "a"[0] && nativeSpeechRoutes[1].path[6] == "s"[0];
  assert nativeControlRoutes[0].path[5] == "a"[0] && nativeControlRoutes[0].path[6] == "l"[0] && nativeControlRoutes[0].path[10] == "-"[0];
  assert nativeControlRoutes[1].path[5] == "a"[0] && nativeControlRoutes[1].path[6] == "l"[0] && nativeControlRoutes[1].path[10] == "-"[0];
  assert nativeControlRoutes[2].path[5] == "a"[0] && nativeControlRoutes[2].path[6] == "l"[0] && nativeControlRoutes[2].path[10] == "-"[0];
  assert nativeControlRoutes[3].path[5] == "a"[0] && nativeControlRoutes[3].path[6] == "l"[0] && nativeControlRoutes[3].path[10] == "-"[0];
  assert nativeMessagesReviewRoutes[0].path[5] == "h"[0] && nativeMessagesReviewRoutes[0].path[6] == "o"[0];
  assert nativeMessagesReviewRoutes[1].path[5] == "h"[0] && nativeMessagesReviewRoutes[1].path[6] == "o"[0];
}

lemma CoreNotNativeA(i: int)
  requires 0 <= i < 15
  ensures pageRoutesCore[i] !in nativeSpeechRoutes
  ensures pageRoutesCore[i] !in nativeControlRoutes
  ensures pageRoutesCore[i] !in nativeMessagesReviewRoutes
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesCore[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesCore[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesCore[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesCore[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesCore[4]); }
  else if i == 5 { NotNativeSpeechOrControl(pageRoutesCore[5]); } else if i == 6 { NotNativeSpeechOrControl(pageRoutesCore[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesCore[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesCore[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesCore[9]); }
  else if i == 10 { NotNativeSpeechOrControl(pageRoutesCore[10]); } else if i == 11 { NotNativeSpeechOrControl(pageRoutesCore[11]); } else if i == 12 { NotNativeSpeechOrControl(pageRoutesCore[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesCore[13]); } else { NotNativeSpeechOrControl(pageRoutesCore[14]); }
}

lemma CoreNotNativeB(i: int)
  requires 15 <= i < 33
  ensures pageRoutesCore[i] !in nativeSpeechRoutes
  ensures pageRoutesCore[i] !in nativeControlRoutes
  ensures pageRoutesCore[i] !in nativeMessagesReviewRoutes
{
  if i == 15 { NotNativeSpeechOrControl(pageRoutesCore[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesCore[16]); } else if i == 17 { NotNativeSpeechOrControl(pageRoutesCore[17]); } else if i == 18 { NotNativeSpeechOrControl(pageRoutesCore[18]); } else if i == 19 { NotNativeSpeechOrControl(pageRoutesCore[19]); }
  else if i == 20 { NotNativeSpeechOrControl(pageRoutesCore[20]); } else if i == 21 { NotNativeSpeechOrControl(pageRoutesCore[21]); } else if i == 22 { NotNativeSpeechOrControl(pageRoutesCore[22]); } else if i == 23 { NotNativeSpeechOrControl(pageRoutesCore[23]); } else if i == 24 { NotNativeSpeechOrControl(pageRoutesCore[24]); }
  else if i == 25 { NotNativeSpeechOrControl(pageRoutesCore[25]); } else if i == 26 { NotNativeSpeechOrControl(pageRoutesCore[26]); } else if i == 27 { NotNativeSpeechOrControl(pageRoutesCore[27]); } else if i == 28 { NotNativeSpeechOrControl(pageRoutesCore[28]); } else if i == 29 { NotNativeSpeechOrControl(pageRoutesCore[29]); }
  else if i == 30 { NotNativeSpeechOrControl(pageRoutesCore[30]); } else if i == 31 { NotNativeSpeechOrControl(pageRoutesCore[31]); } else { NotNativeSpeechOrControl(pageRoutesCore[32]); }
}

lemma CoreNotNative(route: Route)
  requires route in pageRoutesCore
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  assert |pageRoutesCore| == 33;
  var i :| 0 <= i < 33 && pageRoutesCore[i] == route;
  if i < 15 { CoreNotNativeA(i); } else { CoreNotNativeB(i); }
}

lemma AppsNotNativeA(i: int)
  requires 0 <= i < 15
  ensures pageRoutesApps[i] !in nativeSpeechRoutes
  ensures pageRoutesApps[i] !in nativeControlRoutes
  ensures pageRoutesApps[i] !in nativeMessagesReviewRoutes
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesApps[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesApps[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesApps[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesApps[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesApps[4]); }
  else if i == 5 { NotNativeSpeechOrControl(pageRoutesApps[5]); } else if i == 6 { NotNativeSpeechOrControl(pageRoutesApps[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesApps[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesApps[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesApps[9]); }
  else if i == 10 { NotNativeSpeechOrControl(pageRoutesApps[10]); } else if i == 11 { NotNativeSpeechOrControl(pageRoutesApps[11]); } else if i == 12 { NotNativeSpeechOrControl(pageRoutesApps[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesApps[13]); } else { NotNativeSpeechOrControl(pageRoutesApps[14]); }
}

lemma AppsNotNativeB(i: int)
  requires 15 <= i < 33
  ensures pageRoutesApps[i] !in nativeSpeechRoutes
  ensures pageRoutesApps[i] !in nativeControlRoutes
  ensures pageRoutesApps[i] !in nativeMessagesReviewRoutes
{
  if i == 15 { NotNativeSpeechOrControl(pageRoutesApps[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesApps[16]); } else if i == 17 { NotNativeSpeechOrControl(pageRoutesApps[17]); } else if i == 18 { NotNativeSpeechOrControl(pageRoutesApps[18]); } else if i == 19 { NotNativeSpeechOrControl(pageRoutesApps[19]); }
  else if i == 20 { NotNativeSpeechOrControl(pageRoutesApps[20]); } else if i == 21 { NotNativeSpeechOrControl(pageRoutesApps[21]); } else if i == 22 { NotNativeSpeechOrControl(pageRoutesApps[22]); } else if i == 23 { NotNativeSpeechOrControl(pageRoutesApps[23]); } else if i == 24 { NotNativeSpeechOrControl(pageRoutesApps[24]); }
  else if i == 25 { NotNativeSpeechOrControl(pageRoutesApps[25]); } else if i == 26 { NotNativeSpeechOrControl(pageRoutesApps[26]); } else if i == 27 { NotNativeSpeechOrControl(pageRoutesApps[27]); } else if i == 28 { NotNativeSpeechOrControl(pageRoutesApps[28]); } else if i == 29 { NotNativeSpeechOrControl(pageRoutesApps[29]); }
  else if i == 30 { NotNativeSpeechOrControl(pageRoutesApps[30]); } else if i == 31 { NotNativeSpeechOrControl(pageRoutesApps[31]); } else { NotNativeSpeechOrControl(pageRoutesApps[32]); }
}

lemma AppsNotNative(route: Route)
  requires route in pageRoutesApps
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  assert |pageRoutesApps| == 33;
  var i :| 0 <= i < 33 && pageRoutesApps[i] == route;
  if i < 15 { AppsNotNativeA(i); } else { AppsNotNativeB(i); }
}

lemma WorkflowsNotNativeA(i: int)
  requires 0 <= i < 10
  ensures pageRoutesWorkflows[i] !in nativeSpeechRoutes
  ensures pageRoutesWorkflows[i] !in nativeControlRoutes
  ensures pageRoutesWorkflows[i] !in nativeMessagesReviewRoutes
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesWorkflows[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesWorkflows[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesWorkflows[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesWorkflows[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesWorkflows[4]); }
  else if i == 5 { NotNativeSpeechOrControl(pageRoutesWorkflows[5]); } else if i == 6 { NotNativeSpeechOrControl(pageRoutesWorkflows[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesWorkflows[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesWorkflows[8]); } else { NotNativeSpeechOrControl(pageRoutesWorkflows[9]); }
}

lemma WorkflowsNotNativeB(i: int)
  requires 10 <= i < 20
  ensures pageRoutesWorkflows[i] !in nativeSpeechRoutes
  ensures pageRoutesWorkflows[i] !in nativeControlRoutes
  ensures pageRoutesWorkflows[i] !in nativeMessagesReviewRoutes
{
  if i == 10 { NotNativeSpeechOrControl(pageRoutesWorkflows[10]); } else if i == 11 { NotNativeSpeechOrControl(pageRoutesWorkflows[11]); } else if i == 12 { NotNativeSpeechOrControl(pageRoutesWorkflows[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesWorkflows[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesWorkflows[14]); }
  else if i == 15 { NotNativeSpeechOrControl(pageRoutesWorkflows[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesWorkflows[16]); } else if i == 17 { NotNativeSpeechOrControl(pageRoutesWorkflows[17]); } else if i == 18 { NotNativeSpeechOrControl(pageRoutesWorkflows[18]); } else { NotNativeSpeechOrControl(pageRoutesWorkflows[19]); }
}

lemma WorkflowsNotNativeC(i: int)
  requires 20 <= i < 30
  ensures pageRoutesWorkflows[i] !in nativeSpeechRoutes
  ensures pageRoutesWorkflows[i] !in nativeControlRoutes
  ensures pageRoutesWorkflows[i] !in nativeMessagesReviewRoutes
{
}

lemma WorkflowsNotNative(route: Route)
  requires route in pageRoutesWorkflows
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  assert |pageRoutesWorkflows| == 30;
  var i :| 0 <= i < 30 && pageRoutesWorkflows[i] == route;
  if i < 10 { WorkflowsNotNativeA(i); } else if i < 20 { WorkflowsNotNativeB(i); } else { WorkflowsNotNativeC(i); }
}

lemma TasksWalletNotNativeA(i: int)
  requires 0 <= i < 10
  ensures pageRoutesTasksWallet[i] !in nativeSpeechRoutes
  ensures pageRoutesTasksWallet[i] !in nativeControlRoutes
  ensures pageRoutesTasksWallet[i] !in nativeMessagesReviewRoutes
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesTasksWallet[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesTasksWallet[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesTasksWallet[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesTasksWallet[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesTasksWallet[4]); }
  else if i == 5 { NotNativeSpeechOrControl(pageRoutesTasksWallet[5]); } else if i == 6 { NotNativeSpeechOrControl(pageRoutesTasksWallet[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesTasksWallet[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesTasksWallet[8]); } else { NotNativeSpeechOrControl(pageRoutesTasksWallet[9]); }
}

lemma TasksWalletNotNativeB(i: int)
  requires 10 <= i < 20
  ensures pageRoutesTasksWallet[i] !in nativeSpeechRoutes
  ensures pageRoutesTasksWallet[i] !in nativeControlRoutes
  ensures pageRoutesTasksWallet[i] !in nativeMessagesReviewRoutes
{
  if i == 10 { NotNativeSpeechOrControl(pageRoutesTasksWallet[10]); } else if i == 11 { NotNativeSpeechOrControl(pageRoutesTasksWallet[11]); } else if i == 12 { NotNativeSpeechOrControl(pageRoutesTasksWallet[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesTasksWallet[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesTasksWallet[14]); }
  else if i == 15 { NotNativeSpeechOrControl(pageRoutesTasksWallet[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesTasksWallet[16]); } else if i == 17 { NotNativeSpeechOrControl(pageRoutesTasksWallet[17]); } else if i == 18 { NotNativeSpeechOrControl(pageRoutesTasksWallet[18]); } else { NotNativeSpeechOrControl(pageRoutesTasksWallet[19]); }
}

lemma TasksWalletNotNativeC(i: int)
  requires 20 <= i < 30
  ensures pageRoutesTasksWallet[i] !in nativeSpeechRoutes
  ensures pageRoutesTasksWallet[i] !in nativeControlRoutes
  ensures pageRoutesTasksWallet[i] !in nativeMessagesReviewRoutes
{
  if i == 20 { NotNativeSpeechOrControl(pageRoutesTasksWallet[20]); } else if i == 21 { NotNativeSpeechOrControl(pageRoutesTasksWallet[21]); } else if i == 22 { NotNativeSpeechOrControl(pageRoutesTasksWallet[22]); } else if i == 23 { NotNativeSpeechOrControl(pageRoutesTasksWallet[23]); } else if i == 24 { NotNativeSpeechOrControl(pageRoutesTasksWallet[24]); }
  else if i == 25 { NotNativeSpeechOrControl(pageRoutesTasksWallet[25]); } else if i == 26 { NotNativeSpeechOrControl(pageRoutesTasksWallet[26]); } else if i == 27 { NotNativeSpeechOrControl(pageRoutesTasksWallet[27]); } else if i == 28 { NotNativeSpeechOrControl(pageRoutesTasksWallet[28]); } else { NotNativeSpeechOrControl(pageRoutesTasksWallet[29]); }
}

lemma TasksWalletNotNativeD(i: int)
  requires 30 <= i < 41
  ensures pageRoutesTasksWallet[i] !in nativeSpeechRoutes
  ensures pageRoutesTasksWallet[i] !in nativeControlRoutes
  ensures pageRoutesTasksWallet[i] !in nativeMessagesReviewRoutes
{
  if i == 30 { NotNativeSpeechOrControl(pageRoutesTasksWallet[30]); } else if i == 31 { NotNativeSpeechOrControl(pageRoutesTasksWallet[31]); } else if i == 32 { NotNativeSpeechOrControl(pageRoutesTasksWallet[32]); } else if i == 33 { NotNativeSpeechOrControl(pageRoutesTasksWallet[33]); }
  else if i == 34 { NotNativeSpeechOrControl(pageRoutesTasksWallet[34]); } else if i == 35 { NotNativeSpeechOrControl(pageRoutesTasksWallet[35]); } else if i == 36 { NotNativeSpeechOrControl(pageRoutesTasksWallet[36]); } else if i == 37 { NotNativeSpeechOrControl(pageRoutesTasksWallet[37]); }
  else if i == 38 { NotNativeSpeechOrControl(pageRoutesTasksWallet[38]); } else if i == 39 { NotNativeSpeechOrControl(pageRoutesTasksWallet[39]); } else { NotNativeSpeechOrControl(pageRoutesTasksWallet[40]); }
}

lemma TasksWalletNotNative(route: Route)
  requires route in pageRoutesTasksWallet
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  assert |pageRoutesTasksWallet| == 41;
  var i :| 0 <= i < 41 && pageRoutesTasksWallet[i] == route;
  if i < 10 { TasksWalletNotNativeA(i); } else if i < 20 { TasksWalletNotNativeB(i); } else if i < 30 { TasksWalletNotNativeC(i); } else { TasksWalletNotNativeD(i); }
}

lemma MessagingNotNativeA(i: int)
  requires 0 <= i < 12
  ensures pageRoutesMessaging[i] !in nativeSpeechRoutes
  ensures pageRoutesMessaging[i] !in nativeControlRoutes
  ensures pageRoutesMessaging[i] !in nativeMessagesReviewRoutes
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesMessaging[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesMessaging[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesMessaging[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesMessaging[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesMessaging[4]); }
  else if i == 5 { NotNativeSpeechOrControl(pageRoutesMessaging[5]); } else if i == 6 { NotNativeSpeechOrControl(pageRoutesMessaging[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesMessaging[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesMessaging[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesMessaging[9]); }
  else if i == 10 { NotNativeSpeechOrControl(pageRoutesMessaging[10]); } else { NotNativeSpeechOrControl(pageRoutesMessaging[11]); }
}

lemma MessagingNotNativeB(i: int)
  requires 12 <= i < 26
  ensures pageRoutesMessaging[i] !in nativeSpeechRoutes
  ensures pageRoutesMessaging[i] !in nativeControlRoutes
  ensures pageRoutesMessaging[i] !in nativeMessagesReviewRoutes
{
  if i == 12 { NotNativeSpeechOrControl(pageRoutesMessaging[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesMessaging[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesMessaging[14]); } else if i == 15 { NotNativeSpeechOrControl(pageRoutesMessaging[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesMessaging[16]); }
  else if i == 17 { NotNativeSpeechOrControl(pageRoutesMessaging[17]); } else if i == 18 { NotNativeSpeechOrControl(pageRoutesMessaging[18]); } else if i == 19 { NotNativeSpeechOrControl(pageRoutesMessaging[19]); } else if i == 20 { NotNativeSpeechOrControl(pageRoutesMessaging[20]); } else if i == 21 { NotNativeSpeechOrControl(pageRoutesMessaging[21]); }
  else if i == 22 { NotNativeSpeechOrControl(pageRoutesMessaging[22]); } else if i == 23 { NotNativeSpeechOrControl(pageRoutesMessaging[23]); } else if i == 24 { NotNativeSpeechOrControl(pageRoutesMessaging[24]); } else { NotNativeSpeechOrControl(pageRoutesMessaging[25]); }
}

lemma MessagingNotNative(route: Route)
  requires route in pageRoutesMessaging
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  assert |pageRoutesMessaging| == 26;
  var i :| 0 <= i < 26 && pageRoutesMessaging[i] == route;
  if i < 12 { MessagingNotNativeA(i); } else { MessagingNotNativeB(i); }
}

lemma TelegramNotNativeA(i: int)
  requires 0 <= i < 12
  ensures pageRoutesTelegram[i] !in nativeSpeechRoutes
  ensures pageRoutesTelegram[i] !in nativeControlRoutes
  ensures pageRoutesTelegram[i] !in nativeMessagesReviewRoutes
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesTelegram[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesTelegram[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesTelegram[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesTelegram[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesTelegram[4]); }
  else if i == 5 { NotNativeSpeechOrControl(pageRoutesTelegram[5]); } else if i == 6 { NotNativeSpeechOrControl(pageRoutesTelegram[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesTelegram[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesTelegram[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesTelegram[9]); }
  else if i == 10 { NotNativeSpeechOrControl(pageRoutesTelegram[10]); } else { NotNativeSpeechOrControl(pageRoutesTelegram[11]); }
}

lemma TelegramNotNativeB(i: int)
  requires 12 <= i < 24
  ensures pageRoutesTelegram[i] !in nativeSpeechRoutes
  ensures pageRoutesTelegram[i] !in nativeControlRoutes
  ensures pageRoutesTelegram[i] !in nativeMessagesReviewRoutes
{
  if i == 12 { NotNativeSpeechOrControl(pageRoutesTelegram[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesTelegram[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesTelegram[14]); } else if i == 15 { NotNativeSpeechOrControl(pageRoutesTelegram[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesTelegram[16]); }
  else if i == 17 { NotNativeSpeechOrControl(pageRoutesTelegram[17]); } else if i == 18 { NotNativeSpeechOrControl(pageRoutesTelegram[18]); } else if i == 19 { NotNativeSpeechOrControl(pageRoutesTelegram[19]); } else if i == 20 { NotNativeSpeechOrControl(pageRoutesTelegram[20]); }
  else if i == 21 { NotNativeSpeechOrControl(pageRoutesTelegram[21]); } else if i == 22 { NotNativeSpeechOrControl(pageRoutesTelegram[22]); } else { NotNativeSpeechOrControl(pageRoutesTelegram[23]); }
}

lemma TelegramNotNativeC(i: int)
  requires 24 <= i < 32
  ensures pageRoutesTelegram[i] !in nativeSpeechRoutes
  ensures pageRoutesTelegram[i] !in nativeControlRoutes
  ensures pageRoutesTelegram[i] !in nativeMessagesReviewRoutes
{
  if i == 24 { NotNativeSpeechOrControl(pageRoutesTelegram[24]); } else if i == 25 { NotNativeSpeechOrControl(pageRoutesTelegram[25]); } else if i == 26 { NotNativeSpeechOrControl(pageRoutesTelegram[26]); } else if i == 27 { NotNativeSpeechOrControl(pageRoutesTelegram[27]); } else if i == 28 { NotNativeSpeechOrControl(pageRoutesTelegram[28]); }
  else if i == 29 { NotNativeSpeechOrControl(pageRoutesTelegram[29]); } else if i == 30 { NotNativeSpeechOrControl(pageRoutesTelegram[30]); } else { NotNativeSpeechOrControl(pageRoutesTelegram[31]); }
}

lemma TelegramNotNative(route: Route)
  requires route in pageRoutesTelegram
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  assert |pageRoutesTelegram| == 32;
  var i :| 0 <= i < 32 && pageRoutesTelegram[i] == route;
  if i < 12 { TelegramNotNativeA(i); } else if i < 24 { TelegramNotNativeB(i); } else { TelegramNotNativeC(i); }
}

lemma SignalAuthNotNativeA(i: int)
  requires 0 <= i < 12
  ensures pageRoutesSignalAuth[i] !in nativeSpeechRoutes
  ensures pageRoutesSignalAuth[i] !in nativeControlRoutes
  ensures pageRoutesSignalAuth[i] !in nativeMessagesReviewRoutes
  ensures !pageRoutesSignalAuth[i].stream
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesSignalAuth[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesSignalAuth[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesSignalAuth[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesSignalAuth[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesSignalAuth[4]); } else if i == 5 { NotNativeSpeechOrControl(pageRoutesSignalAuth[5]); }
  else if i == 6 { NotNativeSpeechOrControl(pageRoutesSignalAuth[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesSignalAuth[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesSignalAuth[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesSignalAuth[9]); } else if i == 10 { NotNativeSpeechOrControl(pageRoutesSignalAuth[10]); } else { NotNativeSpeechOrControl(pageRoutesSignalAuth[11]); }
}

lemma SignalAuthNotNativeB(i: int)
  requires 12 <= i < 24
  ensures pageRoutesSignalAuth[i] !in nativeSpeechRoutes
  ensures pageRoutesSignalAuth[i] !in nativeControlRoutes
  ensures pageRoutesSignalAuth[i] !in nativeMessagesReviewRoutes
  ensures !pageRoutesSignalAuth[i].stream
{
  if i == 12 { NotNativeSpeechOrControl(pageRoutesSignalAuth[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesSignalAuth[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesSignalAuth[14]); } else if i == 15 { NotNativeSpeechOrControl(pageRoutesSignalAuth[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesSignalAuth[16]); } else if i == 17 { NotNativeSpeechOrControl(pageRoutesSignalAuth[17]); }
  else if i == 18 { NotNativeSpeechOrControl(pageRoutesSignalAuth[18]); } else if i == 19 { NotNativeSpeechOrControl(pageRoutesSignalAuth[19]); } else if i == 20 { NotNativeSpeechOrControl(pageRoutesSignalAuth[20]); } else if i == 21 { NotNativeSpeechOrControl(pageRoutesSignalAuth[21]); } else if i == 22 { NotNativeSpeechOrControl(pageRoutesSignalAuth[22]); } else { NotNativeSpeechOrControl(pageRoutesSignalAuth[23]); }
}

lemma SignalAuthNotNative(route: Route)
  requires route in pageRoutesSignalAuth
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
  ensures !route.stream
{
  assert |pageRoutesSignalAuth| == 24;
  var i :| 0 <= i < 24 && pageRoutesSignalAuth[i] == route;
  if i < 12 { SignalAuthNotNativeA(i); } else { SignalAuthNotNativeB(i); }
}

lemma SignalChatNotNativeA(i: int)
  requires 0 <= i < 12
  ensures pageRoutesSignalChat[i] !in nativeSpeechRoutes
  ensures pageRoutesSignalChat[i] !in nativeControlRoutes
  ensures pageRoutesSignalChat[i] !in nativeMessagesReviewRoutes
  ensures !pageRoutesSignalChat[i].stream
{
  if i == 0 { NotNativeSpeechOrControl(pageRoutesSignalChat[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesSignalChat[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesSignalChat[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesSignalChat[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesSignalChat[4]); } else if i == 5 { NotNativeSpeechOrControl(pageRoutesSignalChat[5]); }
  else if i == 6 { NotNativeSpeechOrControl(pageRoutesSignalChat[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesSignalChat[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesSignalChat[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesSignalChat[9]); } else if i == 10 { NotNativeSpeechOrControl(pageRoutesSignalChat[10]); } else { NotNativeSpeechOrControl(pageRoutesSignalChat[11]); }
}

lemma SignalChatNotNativeB(i: int)
  requires 12 <= i < 23
  ensures pageRoutesSignalChat[i] !in nativeSpeechRoutes
  ensures pageRoutesSignalChat[i] !in nativeControlRoutes
  ensures pageRoutesSignalChat[i] !in nativeMessagesReviewRoutes
  ensures !pageRoutesSignalChat[i].stream
{
  if i == 12 { NotNativeSpeechOrControl(pageRoutesSignalChat[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesSignalChat[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesSignalChat[14]); } else if i == 15 { NotNativeSpeechOrControl(pageRoutesSignalChat[15]); } else if i == 16 { NotNativeSpeechOrControl(pageRoutesSignalChat[16]); } else if i == 17 { NotNativeSpeechOrControl(pageRoutesSignalChat[17]); }
  else if i == 18 { NotNativeSpeechOrControl(pageRoutesSignalChat[18]); } else if i == 19 { NotNativeSpeechOrControl(pageRoutesSignalChat[19]); } else if i == 20 { NotNativeSpeechOrControl(pageRoutesSignalChat[20]); } else if i == 21 { NotNativeSpeechOrControl(pageRoutesSignalChat[21]); } else { NotNativeSpeechOrControl(pageRoutesSignalChat[22]); }
}

lemma SignalChatNotNative(route: Route)
  requires route in pageRoutesSignalChat
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
  ensures !route.stream
{
  assert |pageRoutesSignalChat| == 23;
  var i :| 0 <= i < 23 && pageRoutesSignalChat[i] == route;
  if i < 12 { SignalChatNotNativeA(i); } else { SignalChatNotNativeB(i); }
}

lemma SignalGroupNotNative(route: Route)
  requires route in pageRoutesSignalGroup
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
  ensures !route.stream
{
  assert |pageRoutesSignalGroup| == 16;
  var i :| 0 <= i < 16 && pageRoutesSignalGroup[i] == route;
  if i == 0 { NotNativeSpeechOrControl(pageRoutesSignalGroup[0]); } else if i == 1 { NotNativeSpeechOrControl(pageRoutesSignalGroup[1]); } else if i == 2 { NotNativeSpeechOrControl(pageRoutesSignalGroup[2]); } else if i == 3 { NotNativeSpeechOrControl(pageRoutesSignalGroup[3]); } else if i == 4 { NotNativeSpeechOrControl(pageRoutesSignalGroup[4]); } else if i == 5 { NotNativeSpeechOrControl(pageRoutesSignalGroup[5]); }
  else if i == 6 { NotNativeSpeechOrControl(pageRoutesSignalGroup[6]); } else if i == 7 { NotNativeSpeechOrControl(pageRoutesSignalGroup[7]); } else if i == 8 { NotNativeSpeechOrControl(pageRoutesSignalGroup[8]); } else if i == 9 { NotNativeSpeechOrControl(pageRoutesSignalGroup[9]); } else if i == 10 { NotNativeSpeechOrControl(pageRoutesSignalGroup[10]); } else if i == 11 { NotNativeSpeechOrControl(pageRoutesSignalGroup[11]); }
  else if i == 12 { NotNativeSpeechOrControl(pageRoutesSignalGroup[12]); } else if i == 13 { NotNativeSpeechOrControl(pageRoutesSignalGroup[13]); } else if i == 14 { NotNativeSpeechOrControl(pageRoutesSignalGroup[14]); } else { NotNativeSpeechOrControl(pageRoutesSignalGroup[15]); }
}

lemma SignalNotNative(route: Route)
  requires route in pageRoutesSignal
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
  ensures !route.stream
{
  if route in pageRoutesSignalAuth { SignalAuthNotNative(route); }
  else if route in pageRoutesSignalChat { SignalChatNotNative(route); }
  else { SignalGroupNotNative(route); }
}

lemma lawSignalRoutesAreNonStreaming_ensures(route: Route)
  ensures (lawSignalRoutesAreNonStreaming(route) == true)
{
  if route in signalAccountRoutes {
    SignalNotNative(route);
  }
}

lemma PageRouteNotNative(route: Route)
  requires route in pageRoutes
  ensures route !in nativeSpeechRoutes
  ensures route !in nativeControlRoutes
  ensures route !in nativeMessagesReviewRoutes
{
  if route in pageRoutesCore { CoreNotNative(route); }
  else if route in pageRoutesApps { AppsNotNative(route); }
  else if route in pageRoutesWorkflows { WorkflowsNotNative(route); }
  else if route in pageRoutesTasksWallet { TasksWalletNotNative(route); }
  else if route in pageRoutesMessaging { MessagingNotNative(route); }
  else if route in pageRoutesTelegram { TelegramNotNative(route); }
  else { SignalNotNative(route); }
}

lemma lawSpeechRoutesAreAbsentFromThePage_ensures(route: Route)
  ensures (lawSpeechRoutesAreAbsentFromThePage(route) == true)
{
  if route in pageRoutes {
    PageRouteNotNative(route);
  }
}

lemma lawControlNativeRoutesAreAbsentFromThePage_ensures(controlRoute: Route)
  ensures (lawControlNativeRoutesAreAbsentFromThePage(controlRoute) == true)
{
  if controlRoute in pageRoutes {
    PageRouteNotNative(controlRoute);
  }
}

lemma lawMessagesReviewRoutesAreAbsentFromThePage_ensures(messagesReviewRoute: Route)
  ensures (lawMessagesReviewRoutesAreAbsentFromThePage(messagesReviewRoute) == true)
{
  if messagesReviewRoute in nativeMessagesReviewRoutes {
    if messagesReviewRoute in pageRoutes {
      PageRouteNotNative(messagesReviewRoute);
    }
    assert nativeMessagesReviewRoutes[0] in nativeRoutes;
    assert nativeMessagesReviewRoutes[1] in nativeRoutes;
  }
}

lemma NotOtherCleanup(xs: seq<Route>, m: Method)
  requires m != Method.Post
  requires forall i :: 0 <= i < |xs| ==> xs[i] != Route(m, browserNotesCleanup, false)
  ensures Route(m, browserNotesCleanup, false) !in xs
{
}

lemma lawBrowserNotesCleanupIsOnThePage_ensures(method_: Method)
  ensures (lawBrowserNotesCleanupIsOnThePage(method_) == true)
{
  var r := Route(method_, browserNotesCleanup, false);
  if method_ == Method.Post {
    assert pageRoutesWorkflows[11] == r;
    assert r in pageRoutesWorkflows;
    assert r in pageRoutes;
  } else {
    NotOtherCleanup(pageRoutesCore, method_);
    NotOtherCleanup(pageRoutesApps, method_);
    NotOtherCleanup(pageRoutesWorkflows, method_);
    NotOtherCleanup(pageRoutesTasksWallet, method_);
    NotOtherCleanup(pageRoutesMessaging, method_);
    NotOtherCleanup(pageRoutesTelegram, method_);
    NotOtherCleanup(pageRoutesSignalAuth, method_);
    NotOtherCleanup(pageRoutesSignalChat, method_);
    NotOtherCleanup(pageRoutesSignalGroup, method_);
  }
}
