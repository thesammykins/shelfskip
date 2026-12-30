// Cue controls. A bent lower edge, a short shelf or a clipped shoulder unites the frames.
const {transform}=require('./cue.js');
const icons={};
function symbol(id,label,...pens) {
  if(icons[id])throw Error(id);
  icons[id]={label,d:pens.map(p=>p.startsWith('M')?'2.15 '+p:p).join('\n')};
}
const path=key=>icons[key].d;
const mirror=d=>transform(d,([x,y])=>[24-x,y],1,true);
const flip=d=>transform(d,([x,y])=>[x,24-y],1,true);
function hoop(x,y,r,p=2.15) {
  const k=.585*r;
  return `${p} M${x} ${y-r} C${x+k} ${y-r} ${x+r} ${y-k} ${x+r} ${y} C${x+r} ${y+k} ${x+k} ${y+r} ${x} ${y+r} C${x-k} ${y+r} ${x-r} ${y+k} ${x-r} ${y} C${x-r} ${y-k} ${x-k} ${y-r} ${x} ${y-r} Z`;
}
const frame='M6.25 4.75 L16.5 4.75 Q21.25 4.75 21.25 9.5 L21.25 16.5 Q21.25 19.25 18.5 19.25 L7.5 19.25 Q2.75 19.25 2.75 14.5 L2.75 8.25 Q2.75 4.75 6.25 4.75 Z';
const check='M4 12.25 L9.25 17.5 L20 6.5';
const home='M3.25 11 Q3.25 9 4.75 7.8 L10.2 3.7 Q12 2.35 13.8 3.7 L19.25 7.8 Q20.75 9 20.75 11 L20.75 17.6 Q20.75 21 17.35 21 L6.65 21 Q3.25 21 3.25 17.6 Z';
symbol('home','Home',home,'2.65 M9 16.5 L15 16.5');
symbol('library','Library','3 M4 5 L4 18.5 M9.8 3.75 L9.8 18.5','2.25 M14.2 6.75 L18 5.75 L21 18 L17.2 19 Z');
symbol('search','Search',hoop(10,10,7.25,2.45),'2.8 M15.6 15.6 L20.75 20.75');
symbol('live-tv','Live TV',frame,'M9 12 L9 12.1 M15 12 L15 12.1','2.4 M12 9 L12 15 M6 11.25 L6 12.75 M18 11.25 L18 12.75');
symbol('download','Downloads','2.45 M12 3.25 L12 14.75 M6.75 10 L12 15.25 L17.25 10','M3.5 16.5 Q3.5 20.5 7.5 20.5 L16.5 20.5 Q20.5 20.5 20.5 16.5');
symbol('bookmark','Watchlist','F M5 6.5 Q5 2.4 9 2.4 L14.5 2.4 Q19 2.4 19 7 L19 20 Q19 22.7 16.85 21.2 L12 17.7 L7.15 21.2 Q5 22.7 5 20 Z M9.5 6.9 Q8.35 6.9 8.35 8.05 Q8.35 9.2 9.5 9.2 L14.5 9.2 Q15.65 9.2 15.65 8.05 Q15.65 6.9 14.5 6.9 Z');
symbol('account','Profiles',hoop(12,7.3,4.05),'M3.8 20 C4.3 16.2 7.2 14.7 12 14.7 C16.8 14.7 19.7 16.2 20.2 20 Q18 21 12 21 Q6 21 3.8 20 Z');
symbol('settings','Settings','2.15 M3 7.25 L5.25 7.25 M11.5 7.25 L21 7.25 M21 16.75 L18.75 16.75 M12.5 16.75 L3 16.75',hoop(8.4,7.25,3.1),hoop(15.6,16.75,3.1));
symbol('party','Watch Together',hoop(8.5,7.9,3.8),'M2.25 19.75 C2.25 13.2 14.75 13.2 14.75 19.75 M15.5 5 C20.7 4.5 20.7 12.1 15.5 11.6 M17.3 15.1 Q21.3 15.9 21.6 19.75');
symbol('more','More','4.2 M4.5 12 M12 12 M19.5 12');
symbol('back','Back','2.45 M10.25 4.8 L3.5 11.1 Q2.55 12 3.5 12.9 L10.25 19.2 M4 12 L20.25 12');
symbol('chevron','Open','2.5 M8.75 5.6 L15.1 11.25 Q16 12 15.1 12.75 L8.75 18.4');
symbol('down','Jump down',transform(path('back'),([x,y])=>[y,24-x],1,true));
symbol('up','Move up',flip(path('down')));
symbol('grid','Show as posters','F M3 5 Q3 3 5 3 L7 3 Q10.5 3 10.5 6.5 L10.5 10.5 L3 10.5 Z M13.5 3 L19 3 Q21 3 21 5 L21 10.5 L13.5 10.5 Z M3 13.5 L10.5 13.5 L10.5 21 L5 21 Q3 21 3 19 Z M13.5 13.5 L21 13.5 L21 19 Q21 21 19 21 L17 21 Q13.5 21 13.5 17.5 Z');
symbol('list','Show as a list','2.25 M9 5.5 L20 5.5 M9 12 L20 12 M9 18.5 L16.5 18.5','3.15 M4 5.5 M4 12 M4 18.5');
symbol('movies','Films','M3.25 9 L20.75 5.3 L20 2.5 L3 6.1 L3.25 16.5 Q3.25 20.75 7.5 20.75 L17.5 20.75 Q20.75 20.75 20.75 17.5 L20.75 10.5 L3.5 10.5 M8 15.75 L13.75 15.75');
symbol('shows','TV shows',transform('2.15 '+frame,([x,y])=>[x,y*.89-.35],1,true),'M8 21 L16 21');
symbol('play','Play','F M5.65 6.1 Q5.65 1.25 9.85 3.7 L19.6 9.65 Q23.2 12 19.6 14.35 L9.85 20.3 Q5.65 22.75 5.65 17.9 Z');
symbol('pause','Pause','F M5 6 Q5 3.25 7.75 3.25 L9.2 3.25 Q10.25 3.25 10.25 4.3 L10.25 18 Q10.25 20.75 7.5 20.75 L6.05 20.75 Q5 20.75 5 19.7 Z M13.75 6 Q13.75 3.25 16.5 3.25 L17.95 3.25 Q19 3.25 19 4.3 L19 18 Q19 20.75 16.25 20.75 L14.8 20.75 Q13.75 20.75 13.75 19.7 Z');
symbol('skip-next','Next chapter',transform(path('play'),([x,y])=>[x*.75-.75,y*.85+1.8],1,true),'3 M19.5 5.5 L19.5 18.5');
symbol('skip-previous','Previous chapter',mirror(path('skip-next')));
// An open return frees the lower half for the number. Mirror only the arrow;
// slide the upright digits toward its tip to clear the curved tail at 16 px.
const turn='2.25 M6.05 1.65 L2 4.55 L6.05 7.45 M3 4.55 L13.2 4.55 C18.8 4.55 22.2 7.2 22.2 11.85';
const mini={
  5:'2.2 M13.15 12.85 L7.85 12.85 L7.5 16.7 Q13.35 15.3 13.35 18.9 C13.35 21.35 10.35 22.15 7.4 20.85',
  10:'2.15 M3.45 14.8 L6.15 12.9 L6.15 21.25 M11.15 16.45 Q11.15 12.75 14.05 12.75 Q16.95 12.75 16.95 16.45 L16.95 17.75 Q16.95 21.45 14.05 21.45 Q11.15 21.45 11.15 17.75 Z',
  30:'2 M3.35 13.25 C8.2 11.05 9.85 16.5 5.4 16.9 C9.75 17.1 8.7 23 3.2 20.9 M12.3 16.35 Q12.3 12.75 14.85 12.75 Q17.4 12.75 17.4 16.35 L17.4 17.85 Q17.4 21.45 14.85 21.45 Q12.3 21.45 12.3 17.85 Z'
};
for(const [n,p] of Object.entries(mini)) {
  symbol('back-'+n,`Back ${n} seconds`,turn,p);
  symbol('forward-'+n,`Forward ${n} seconds`,mirror(turn),transform(p,([x,y])=>[x+3.4,y],1,true));
}
symbol('start-over','Start over','2.3 M3.75 3.8 L3.75 9 L9 9 M4 8.5 C6.75 1.25 20.75 1.1 20.75 12 C20.75 22.85 6 23.8 3.5 14');
symbol('audio','Audio','2.55 M3.1 10 L3.1 14 M7.55 6 L7.55 18 M12 3 L12 21 M16.45 8 L16.45 16 M20.9 10 L20.9 14');
symbol('subtitles','Subtitles',frame,'1.95 M6.6 11.1 L8.9 11.1 M12.7 11.1 L17.6 11.1 M6.6 15 L12.1 15 M15.75 15 L17.6 15');
symbol('chapters','Chapters and info','2.2 M3.25 4.5 L3.25 19.5 M8.25 5.75 L20.5 5.75 M8.25 12 L16.5 12 M8.25 18.25 L20.5 18.25');
symbol('queue','Queue','M3 5 L20 5 M3 11 L11 11 M3 17 L8.5 17',transform(path('play'),([x,y])=>[x*.57+9.35,y*.57+8.9],1,true));
symbol('stats','Stats for nerds','2.55 M4 12 L4 20 M9.35 4 L9.35 20 M14.65 9 L14.65 20 M20 6.5 L20 20');
symbol('speed','Speed','2.15 M4.3 18 C-.5 11.5 4.25 4.5 12 4.5 C19.75 4.5 24 12.25 19.7 18 L4.3 18 M11.5 14.25 L16.1 9.25','3.4 M11.5 14.25');
const speaker='F M2 10 Q2 8 4 8 L6.2 8 L10.3 4.4 Q12.5 2.5 12.5 5.4 L12.5 18.6 Q12.5 21.5 10.3 19.6 L6.2 16 L4 16 Q2 16 2 14 Z';
symbol('volume','Volume',speaker,'2 M16 8.65 Q18.55 12 16 15.35 M19.25 5.55 Q24 12 19.25 18.45');
symbol('mute','Mute',speaker,'M16.25 9.25 L21.25 14.75 M16.25 14.75 L21.25 9.25');
symbol('brightness','Brightness',hoop(12,12,4.85),'2 M12 2.2 L12 3.3 M12 20.7 L12 21.8 M2.2 12 L3.3 12 M20.7 12 L21.8 12 M5 5 L5.8 5.8 M18.2 18.2 L19 19 M5 19 L5.8 18.2 M18.2 5.8 L19 5');
symbol('picture-in-picture','Picture-in-picture','M9.25 18.75 L7 18.75 Q2.75 18.75 2.75 14.5 L2.75 7.25 Q2.75 4 6 4 L17 4 Q21.25 4 21.25 8.25','F M12 13.25 Q12 11 14.25 11 L18.3 11 Q22 11 22 14.7 L22 18.25 Q22 20.5 19.75 20.5 L15.5 20.5 Q12 20.5 12 17 Z');
symbol('cast','Cast','M3 8 Q3 4.5 6.5 4.5 L16.75 4.5 Q21 4.5 21 8.75 L21 16 Q21 19.5 17.5 19.5 L15.85 19.5 M3 11.75 Q11.3 11.75 11.3 20 M3 15.85 Q7.05 15.85 7.05 20','2.6 M3 20');
symbol('lock-touch','Lock touch controls','M7.25 9.5 L7.25 7.25 C7.25 1 16.75 1 16.75 7.25 L16.75 9.5 M4.5 12.75 Q4.5 9.75 7.5 9.75 L16.5 9.75 Q19.5 9.75 19.5 12.75 L19.5 18 Q19.5 21 16.5 21 L7.5 21 Q4.5 21 4.5 18 Z M12 14 L12 16.75');
symbol('close-player','Close player','2.55 M5.5 5.5 L18.5 18.5 M5.5 18.5 L18.5 5.5');
symbol('clock','Time available',hoop(12,12,9.15),'M12 6.8 L12 12.45 L16 14.5');
symbol('shuffle','Shuffle','M3 6.5 Q7.2 6.5 9.2 9 M3 17.5 C12.35 17.5 10.3 6.5 18.25 6.5 L21 6.5 M16.9 3 L21 6.5 L16.9 10 M14.6 15 Q16.4 17.5 20.75 17.5 M16.9 14 L21 17.5 L16.9 21');
symbol('check','Check','2.7 '+check);
const tick='2.12 M7.7 12.45 L10.65 15.4 L16.6 9.2';
symbol('watched','Watched',hoop(12,12,8.45,3.15),tick);
symbol('unwatched','Mark watched','M20.9 12.85 C20.5 18 17.45 21 12 21 C6 21 3 17.7 3 12 C3 6.2 6.5 3 12 3 Q15 3 17 4.2','M8.6 11.35 L11.55 14.25 L21 5.9');
symbol('not-watched','Not watched',hoop(12,12,9));
symbol('home-outline','Not on Home',home);
symbol('download-done','Downloaded','2.35 M6.25 9.3 L10 13.05 L18.25 4.8',path('download').split('\n')[1]);
symbol('bookmark-pending','Checking Watchlist','M5.75 6.75 Q5.75 3.25 9.25 3.25 L14.5 3.25 Q18.25 3.25 18.25 7 L18.25 20.6 L12 16.35 L5.75 20.6 Z');
symbol('bookmark-add','Add to Watchlist','M10 3.25 L9.25 3.25 Q5.75 3.25 5.75 6.75 L5.75 20.6 L12 16.35 L18.25 20.6 L18.25 13.5 M14.3 6.5 L21.1 6.5 M17.7 3.1 L17.7 9.9');
symbol('bookmark-error','Check Watchlist again',path('bookmark-pending'),'1.95 M12 6.8 L12 9.5','2.2 M12 12.95');
symbol('info','More info',hoop(12,12,9.15),'2.2 M11.8 11.6 L11.8 16.5 L13.3 16.5','2.65 M11.85 7.6');
symbol('mic','Voice search','M8.5 6 Q8.5 2.5 12 2.5 Q15.5 2.5 15.5 6 L15.5 10 Q15.5 13.5 12 13.5 Q8.5 13.5 8.5 10 Z M4.5 10 Q4.5 17.4 12 17.4 Q19.5 17.4 19.5 10 M12 17.4 L12 21.4');
symbol('add','Add','2.55 M4.75 12 L19.25 12 M12 4.75 L12 19.25');
symbol('refresh','Refresh','M3.2 9 C5.5 1.6 16.5 1 20.25 8.5 M20.25 3.5 L20.25 8.5 L15.25 8.5 M20.8 15 C18.5 22.4 7.5 23 3.75 15.5 M3.75 20.5 L3.75 15.5 L8.75 15.5');
symbol('refreshing','Refreshing','M5.1 3.4 L18.9 3.4 Q18.9 9 12 12 Q5.1 9 5.1 3.4 Z M5.1 20.6 L18.9 20.6 Q18.9 15 12 12 Q5.1 15 5.1 20.6 Z');
symbol('delete','Delete','M3.5 6 L20.5 6 M9 3 L15 3 M5.3 6 L6.35 18 Q6.6 21 9.6 21 L14.4 21 Q17.4 21 17.65 18 L18.7 6 M12 10 L12 16.7');
symbol('handle','Move','3.6 M8 5 M16 5 M8 12 M16 12 M8 19 M16 19');
symbol('up-down','Moving','M12 3 L12 21 M7.25 7.6 L12 3 L16.75 7.6 M7.25 16.4 L12 21 L16.75 16.4');
symbol('appearance','Appearance',hoop(12,12,9.1),'F M12 3 Q20.85 3 20.85 12 Q20.85 21 12 21 Z');
symbol('edit','Edit','M3.25 20.55 L4.55 15 L15.65 3.9 Q17.9 1.65 20.1 3.9 Q22.35 6.1 20.1 8.35 L9 19.45 Z M13.3 6.3 L17.7 10.7');
symbol('undo','Undo','M8.75 4 L3 9.25 L8.75 14.5 M4.5 9.25 L14.25 9.25 C22.75 9.25 22.75 19.75 14.25 19.75 L9 19.75');
symbol('versions','Play Version','M3 8.75 L3 16.25 Q3 20.5 7.25 20.5 L16.1 20.5 M7.3 6.25 Q7.3 3.5 10.05 3.5 L17 3.5 Q21.25 3.5 21.25 7.75 L21.25 13.5 Q21.25 16.25 18.5 16.25 L11.55 16.25 Q7.3 16.25 7.3 12 Z');
symbol('wide','Wide',frame);
symbol('poster','Poster',transform('2.15 '+frame,([x,y])=>[24-y,x],1,true));
symbol('genre','Genre','M3 6.4 Q3 3.25 6.5 3.25 L12 3.25 L20.5 11.75 Q22.25 13.5 20.5 15.25 L15.25 20.5 Q13.5 22.25 11.75 20.5 L3 11.75 Z','3 M8.1 8.15');
symbol('released','Released','M6.75 5 L17.25 5 Q21 5 21 8.75 L21 17 Q21 20.75 17.25 20.75 L6.75 20.75 Q3 20.75 3 17 L3 8.75 Q3 5 6.75 5 Z M8 2.8 L8 7 M16 2.8 L16 7 M3 10.25 L21 10.25','3.3 M8 15.5');
symbol('alphabet','Alphabet','M2.3 19 L7.5 5 L12.7 19 M4.5 14.2 L10.4 14.2 M18.7 5 L18.7 18.5 M15.5 15.5 L18.7 19 L21.9 15.5');
symbol('backspace','Delete digit','M2.5 12 L8.25 4.75 L17.5 4.75 Q21.25 4.75 21.25 8.5 L21.25 15.5 Q21.25 19.25 17.5 19.25 L8.25 19.25 Z M11 9.5 L16 14.5 M11 14.5 L16 9.5');
symbol('show-password','Show password','M2 12 C6 2.6 18 2.6 22 12 C18 21.4 6 21.4 2 12 Z',hoop(12,12,2.95));
symbol('hide-password','Hide password','M3 3 L21 21 M9.5 5.3 Q17.6 3.8 22 12 Q21 14 19.3 15.45 M5.75 7.75 Q3.45 9.1 2 12 Q5.75 20.5 15.25 18.55');
symbol('sign-out','Sign out','M10 3 L7 3 Q3.5 3 3.5 6.5 L3.5 17.5 Q3.5 21 7 21 L10 21 M10 12 L21 12 M16.5 7.4 L21 12 L16.5 16.6');
symbol('offline','Offline','M3 3 L21 21 M9.7 5 C14 3 18 6.5 18.5 10 C22 10 23 14 20.75 16.6 M6.6 8.8 C.85 10.9 .85 18.65 7.25 18.65 L14 18.65');
const pin='M8 3.25 L16 3.25 L15.5 9.25 Q19.25 11.35 19.25 14.35 L4.75 14.35 Q4.75 11.35 8.5 9.25 Z';
symbol('pin-outline','Not pinned',pin,'M12 14.35 L12 21');symbol('pin','Pinned','F '+pin,'2.3 M12 13 L12 21');
const star='M12 2.95 L15.05 8.55 L21.55 9.55 L16.95 14.25 L18.05 20.65 L12 17.55 L5.95 20.65 L7.05 14.25 L2.45 9.55 L8.95 8.55 Z';
symbol('star-outline','Empty star','1.9 '+star);symbol('star','Star','F '+star,'1.9 '+star);
symbol('star-half','Half star','1.9 '+star,'F M12 2.95 L12 17.55 L5.95 20.65 L7.05 14.25 L2.45 9.55 L8.95 8.55 Z');
module.exports=icons;
