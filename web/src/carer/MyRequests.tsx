import { useState } from 'react'
import { Link } from 'react-router'
import type { ShiftRequest } from '../api/types'
import { useApi } from '../auth/session'
import { isOngoing, RequestBadge } from '../components/status'
import { ActionNotice, Load, Pager, pounds, readable, ShiftTime } from '../components/ui'
import { type Action, useAction } from '../lib/useAction'
import { useLoad } from '../lib/useLoad'
import { RequestProgress, REQUEST_REASONS, WithdrawButton } from './requests'

export function MyRequests() {
  const api = useApi()
  const [page, setPage] = useState(0)
  const waiting = useLoad('waiting', async () => {
    const found = await Promise.all((['WAITING', 'CHOSEN'] as const).map((state) => api.shiftRequests({ state, page: 0 })))
    return found.flatMap((result) => result.content)
  })
  const earlier = useLoad(String(page), () => api.shiftRequests({ page }))
  const reload = () => {
    waiting.reload()
    earlier.reload()
  }
  const action = useAction(reload)

  return (
    <>
      <ActionNotice action={action} reasons={REQUEST_REASONS} />
      <h2>Waiting for an answer</h2>
      <Load from={waiting}>
        {(requests) => requests.length === 0
          ? <p className="empty">You're not waiting for an answer. <Link to="/open-shifts">See open shifts</Link></p>
          : <Requests requests={requests} action={action} onChange={reload} />}
      </Load>
      <h2>Earlier requests</h2>
      <Load from={earlier}>
        {(result) => {
          const ended = result.content.filter((request) => !isOngoing(request))
          return (
            <>
              {ended.length > 0 ? <Requests requests={ended} action={action} onChange={reload} />
                : result.totalPages <= 1 && <p className="empty">You have no earlier requests.</p>}
              <Pager page={result} onPage={setPage} />
            </>
          )
        }}
      </Load>
    </>
  )
}

function Requests({ requests, action, onChange }: { requests: ShiftRequest[]; action: Action; onChange: () => void }) {
  return (
    <ul className="cards">
      {requests.map((request) => (
        <li key={request.id} className="card">
          <div className="card-head">
            <ShiftTime start={request.startTime} end={request.endTime} />
            <RequestBadge request={request} />
          </div>
          <p>{request.location} · {readable(request.grade)} · {pounds(request.hourlyRate)}</p>
          <RequestProgress request={request} onChange={onChange} />
          {isOngoing(request) && <div className="card-actions"><WithdrawButton request={request} action={action} /></div>}
        </li>
      ))}
    </ul>
  )
}
