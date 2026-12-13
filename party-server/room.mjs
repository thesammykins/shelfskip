import { randomBytes } from 'node:crypto'
import { createServer } from 'node:http'
import { WebSocketServer, WebSocket } from 'ws'

// A blind relay. Clients derive the room locator from an invite this process never sees, and every message
// between the host and a seat is sealed with a key derived from that invite. The relay routes boxes by seat
// number and keeps no content, title, playback state or log.
const maxViewers = Number(process.env.MAX_VIEWERS ?? 4)
if (!Number.isInteger(maxViewers) || maxViewers < 4 || maxViewers > 32) {
  throw new Error('MAX_VIEWERS must be an integer from 4 to 32, including the host')
}
const http = createServer((req, res) => {
  res.writeHead(req.method === 'GET' && req.url === '/healthz' ? 204 : 404).end()
})
const server = new WebSocketServer({ server: http, path: '/party', maxPayload: 8192, perMessageDeflate: false })
http.listen(Number(process.env.PORT ?? 8787), process.env.HOST ?? '127.0.0.1')
const rooms = new Map()
const now = () => Math.floor(performance.now())
const send = (socket, body) => {
  if (socket?.readyState !== WebSocket.OPEN) return
  if (socket.bufferedAmount > 262144) return socket.terminate()
  socket.send(JSON.stringify(body))
}
const isLocator = s => typeof s === 'string' && /^[0-9a-f]{32}$/.test(s)
const isBox = s => typeof s === 'string' && s.length <= 6000 && /^[A-Za-z0-9+/]+={0,2}$/.test(s)

function close(room) {
  rooms.delete(room.id)
  for (const member of room.members.values()) member.socket?.close(4000, 'ended')
  room.members.clear()
  room.seats.clear()
}

function leave(room, member) {
  if (member.seat === 0) return close(room)
  room.members.delete(member.secret)
  room.seats.delete(member.seat)
  member.socket?.close(4000, 'left')
  send(room.host.socket, {seat: member.seat, gone: true})
}

function handle(room, member, msg) {
  if (msg.op === 'ping') return send(member.socket, {pong: true})
  if (msg.op === 'leave') return leave(room, member)
  if (!isBox(msg.box)) return
  if (member.seat !== 0) return send(room.host.socket, {from: member.seat, box: msg.box})
  const guest = room.seats.get(msg.to)
  if (guest && guest.seat !== 0) send(guest.socket, {box: msg.box})
}

server.on('connection', socket => {
  let room, member, count = 0, window = now()
  socket.last = now()
  socket.on('error', () => socket.terminate())
  socket.on('message', (data, binary) => {
    try {
      if (now() - window >= 1000) { count = 0; window = now() }
      // The host answers every seat, so it gets a budget per viewer.
      if (binary || ++count > (member?.seat === 0 ? 30 * maxViewers : 30)) throw Error()
      const msg = JSON.parse(data.toString())
      socket.last = now()
      if (member) {
        if (member.socket === socket && room.members.has(member.secret)) handle(room, member, msg)
        return
      }
      if (!isLocator(msg.room)) throw Error()
      if (msg.op === 'create') {
        if (rooms.size >= 1000) return socket.close(4003, 'busy')
        if (rooms.has(msg.room)) return socket.close(4001, 'invalid')
        room = {id: msg.room, expires: now() + 8 * 3600000, members: new Map(), seats: new Map(), next: 1}
        rooms.set(room.id, room)
        member = room.host = {seat: 0, secret: randomBytes(32).toString('hex')}
      } else {
        room = rooms.get(msg.room)
        if (!room) return socket.close(4001, 'invalid')
        if (msg.op === 'resume') {
          member = room.members.get(msg.secret)
          if (!member) return socket.close(4001, 'invalid')
          member.socket?.close(4000, 'replaced')
        } else if (msg.op === 'join') {
          if (room.members.size >= maxViewers) return socket.close(4002, 'full')
          member = {seat: room.next++, secret: randomBytes(32).toString('hex')}
        } else throw Error()
      }
      room.members.set(member.secret, member)
      room.seats.set(member.seat, member)
      member.socket = socket
      // The host can miss guest departures while its own socket is offline.
      const reserved = member.seat === 0 ? [...room.seats.keys()] : undefined
      send(socket, {seat: member.seat, secret: member.secret, reserved})
      if (member.seat !== 0) send(room.host.socket, {seat: member.seat, online: true})
      else for (const m of room.members.values()) if (m.seat !== 0) send(socket, {seat: m.seat, online: !!m.socket})
    } catch { socket.close(4004, 'invalid') }
  })
  socket.on('close', () => {
    if (!member || member.socket !== socket || !room.members.has(member.secret)) return
    member.socket = null
    member.until = now() + 60000
    if (member.seat !== 0) send(room.host.socket, {seat: member.seat, online: false})
  })
})

setInterval(() => {
  for (const socket of server.clients) if (now() - socket.last > 6500) socket.terminate()
  for (const room of rooms.values()) {
    if (room.expires < now()) close(room)
    for (const member of room.members.values()) if (!member.socket && member.until < now()) leave(room, member)
  }
}, 500)
