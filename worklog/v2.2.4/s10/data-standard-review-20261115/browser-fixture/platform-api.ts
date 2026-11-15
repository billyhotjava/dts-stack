const groups=[{id:"standard-1",code:"STD_PROJECT",name:"项目管理数据标准",domain:"项目管理",currentVersion:"v1",status:"DRAFT"}];
let files=[{id:"file-1",fileName:"标准说明.pdf",fileSize:128,version:"v1",createdDate:"2026-11-15T00:00:00Z"}];
export async function listStandards({keyword,page,size}:any){const rows=groups.filter(g=>!keyword || g.name.includes(keyword) || g.code.includes(keyword));return {content:rows.slice(page*size,(page+1)*size),total:rows.length};}
export async function createStandard(values:any){const row={...values,id:`standard-${groups.length+1}`,currentVersion:values.version};groups.unshift(row);return row;}
export async function listStandardAttachments(){return files;}
export async function getStandardSettings(){return {allowedExtensions:["doc","docx","pdf"],maxFileSize:1048576};}
export async function uploadStandardAttachment(id:string,body:FormData){const file=body.get("file") as File;const row={id:`file-${Date.now()}`,fileName:file.name,fileSize:file.size,version:String(body.get("version")),createdDate:new Date().toISOString()};files=[row,...files];return row;}
export async function deleteStandardAttachment(id:string,fileId:string){files=files.filter(file=>file.id!==fileId);}
