import { Link } from 'react-router'
import { useApi } from '../auth/session'
import { Badge, CarerName, Load, Moment, readable, ShiftTime, TimeLeft } from '../components/ui'
import { useLoad } from '../lib/useLoad'
import { waitingRequests } from './ShiftRequests'

export function RequestList() {
  const api = useApi()
  const requests = useLoad('waiting', async () =>
    (await waitingRequests(api)).sort((a, b) => Date.parse(a.deadline) - Date.parse(b.deadline)))

  return (
    <>
      <header className="page-head"><h1>Requests</h1></header>
      <p className="quiet">Carers who are waiting for your answer. The ones that run out first are at the top.</p>
      <Load from={requests}>
        {(found) =>
          found.length === 0 ? (
            <p className="empty">Nobody is waiting for an answer.</p>
          ) : (
            <div className="table-scroll">
              <table>
                <thead><tr><th>Shift</th><th>Role</th><th>Where</th><th>Carer</th><th>Answer by</th></tr></thead>
                <tbody>
                  {found.map((request) => (
                    <tr key={request.id}>
                      <td>
                        <Link className="row-link" to={`/shifts/${request.bookingId}`}>
                          <ShiftTime start={request.startTime} end={request.endTime} />
                        </Link>
                      </td>
                      <td>{readable(request.grade)}</td>
                      <td>{request.location}</td>
                      <td><CarerName id={request.carerId} /></td>
                      <td>
                        {request.beingReserved ? (
                          <Badge tone="attention">{request.state === 'CHOSEN' ? 'Being booked' : 'Not held yet'}</Badge>
                        ) : (
                          <><Moment at={request.deadline} /><br /><TimeLeft until={request.deadline} onEnd={requests.reload} /></>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )
        }
      </Load>
      <p className="quiet"><button type="button" className="link" onClick={requests.reload}>Refresh</button></p>
    </>
  )
}
