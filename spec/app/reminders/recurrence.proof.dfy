lemma OneDayLater(d: CivilDate)
  requires validDate(d) && (d.year < 9999 || (d.month == 1 && d.day < 31))
  ensures validDate(addOneDay(d)) && dateOrd(addOneDay(d)) > dateOrd(d)
  ensures addOneDay(d).year < 9999 || (addOneDay(d).month == 1 && addOneDay(d).day <= (if d.year < 9999 then 1 else d.day + 1))
{
}

lemma SmallDaysLater(d: CivilDate, days: int)
  requires validDate(d) && (d.year < 9999 || (d.month == 1 && d.day < 24))
  ensures validDate(addSmallDays(d, days)) && dateOrd(addSmallDays(d, days)) > dateOrd(d)
  ensures addSmallDays(d, days).year < 9999 || (addSmallDays(d, days).month == 1 && addSmallDays(d, days).day <= (if d.year < 9999 then 7 else d.day + 7))
{
  var d1 := addOneDay(d);
  OneDayLater(d);
  var d2 := addOneDay(d1);
  OneDayLater(d1);
  var d3 := addOneDay(d2);
  OneDayLater(d2);
  var d4 := addOneDay(d3);
  OneDayLater(d3);
  var d5 := addOneDay(d4);
  OneDayLater(d4);
  var d6 := addOneDay(d5);
  OneDayLater(d5);
  OneDayLater(d6);
}

lemma lawNextOccurrenceStrictlyLater_ensures(d: CivilDate, dow: int, repeat: Repeat)
  ensures (lawNextOccurrenceStrictlyLater(d, dow, repeat) == true)
{
  if validDate(d) && d.year < 9999 && 0 <= dow && dow <= 6 {
    if repeat.Daily? {
      OneDayLater(d);
    } else if repeat.Weekdays? {
      SmallDaysLater(d, weekdayStep(dow));
    } else if repeat.Weekends? {
      SmallDaysLater(d, weekendStep(dow));
    } else if repeat.Weekly? {
      SmallDaysLater(d, 7);
    } else if repeat.Biweekly? {
      SmallDaysLater(d, 7);
      SmallDaysLater(addSmallDays(d, 7), 7);
    }
  }
}
