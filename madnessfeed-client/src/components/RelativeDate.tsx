import { Trans } from "@lingui/react/macro"
import { Tooltip } from "@mantine/core"
import dayjs from "dayjs"
import { Constants } from "@/app/constants"
import { useNow } from "@/hooks/useNow"

export function RelativeDate(
    props: Readonly<{
        date: Date | number | undefined
        /** when set, also shown in the tooltip, e.g. the moment an entry was received from its feed */
        receivedDate?: Date | number
    }>
) {
    const now = useNow(60 * 1000)

    if (!props.date) return <Trans>N/A</Trans>
    const date = dayjs(props.date)
    const published = date.toDate().toLocaleString()
    const received = props.receivedDate ? dayjs(props.receivedDate).toDate().toLocaleString() : undefined
    const label = received ? (
        <>
            <div>
                <Trans>Published: {published}</Trans>
            </div>
            <div>
                <Trans>Received: {received}</Trans>
            </div>
        </>
    ) : (
        published
    )
    return (
        <Tooltip label={label} openDelay={Constants.tooltip.delay}>
            <span>{date.from(dayjs(now))}</span>
        </Tooltip>
    )
}
