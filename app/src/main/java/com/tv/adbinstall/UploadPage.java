package com.tv.adbinstall;

/**
 * 「推送文件」页面的 HTML（与原版逐字一致）。
 * HEAD + 目录绝对路径 + TAIL 拼成完整页面。
 */
final class UploadPage {

    private UploadPage() {
    }

    static final String HEAD =
            "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>ADB 安装器 - 推送文件</title><style>body{font-family:-apple-system,'PingFang SC',sans-serif;margin:0;padding:24px;background:#101214;color:#e8eaed}h1{font-size:20px;margin:0 0 6px}#dir{color:#9aa7b0;font-size:13px;word-break:break-all;margin-bottom:18px}#drop{border:2px dashed #55606a;border-radius:14px;padding:34px 16px;text-align:center;color:#9aa7b0;transition:.2s}#drop.on{border-color:#ffc107;color:#ffc107;background:#1a1d20}input[type=file]{display:none}label.btn{display:inline-block;margin-top:14px;background:#ffc107;color:#20242a;font-weight:600;padding:12px 26px;border-radius:10px;cursor:pointer}#list{margin-top:22px;font-size:14px}#list div{padding:8px 0;border-bottom:1px solid #262b31;display:flex;justify-content:space-between;gap:10px}#list span.s{color:#9aa7b0;flex:0 0 auto}.ok{color:#4caf50}.err{color:#f44336}</style></head><body><h1>推送文件到电视</h1><div id=\"dir\">保存目录：";

    static final String TAIL =
            "</div><div id=\"drop\"><div id=\"tip\">把文件拖到这里，或点击下面的按钮</div><label class=\"btn\" for=\"f\">选择文件</label><input id=\"f\" type=\"file\" multiple></div><div id=\"list\"></div><script>var drop=document.getElementById('drop'),tip=document.getElementById('tip'),list=document.getElementById('list');function fmt(n){if(n<1024)return n+' B';if(n<1048576)return (n/1024).toFixed(1)+' KB';if(n<1073741824)return (n/1048576).toFixed(1)+' MB';return (n/1073741824).toFixed(2)+' GB'}function row(name,size,cls){var d=document.createElement('div');d.innerHTML='<span>'+name+'</span><span class=\"s '+(cls||'')+'\">'+size+'</span>';list.insertBefore(d,list.firstChild)}function send(files){for(var i=0;i<files.length;i++){(function(file){var fd=new FormData();fd.append('file',file,file.name);var xhr=new XMLHttpRequest();xhr.open('POST','/upload');tip.textContent='正在上传 '+file.name+' …';xhr.upload.onprogress=function(e){if(e.lengthComputable){tip.textContent='正在上传 '+file.name+' '+Math.round(e.loaded*100/e.total)+'%'}};xhr.onload=function(){var ok=false;try{ok=JSON.parse(xhr.responseText).ok}catch(e){}row(file.name,fmt(file.size),ok?'ok':'err');tip.textContent=ok?'上传完成，可继续':('失败：'+xhr.responseText)};xhr.onerror=function(){row(file.name,fmt(file.size),'err');tip.textContent='网络错误'};xhr.send(fd)})(files[i])}}document.getElementById('f').onchange=function(e){send(e.target.files)};['dragenter','dragover'].forEach(function(t){drop.addEventListener(t,function(e){e.preventDefault();drop.classList.add('on')})});['dragleave','drop'].forEach(function(t){drop.addEventListener(t,function(e){e.preventDefault();drop.classList.remove('on')})});drop.addEventListener('drop',function(e){send(e.dataTransfer.files)});fetch('/files').then(function(r){return r.json()}).then(function(j){j.files.forEach(function(f){row(f.name,fmt(f.size))})}).catch(function(){});</script></body></html>";
}
