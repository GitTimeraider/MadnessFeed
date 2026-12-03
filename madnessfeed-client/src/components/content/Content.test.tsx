import { MantineProvider } from "@mantine/core"
import { render } from "@testing-library/react"
import { describe, expect, it } from "vitest"
import { Content } from "@/components/content/Content"

describe("Content component", () => {
    it("renders basic content", () => {
        const { container } = render(<Content content="<p>Hello World</p>" />, { wrapper: MantineProvider })
        expect(container.querySelector("p")).toHaveTextContent("Hello World")
    })

    it("renders highlighted text when highlight prop is provided", () => {
        const { container } = render(<Content content="Hello World" highlight="World" />, { wrapper: MantineProvider })
        expect(container.querySelector("mark")).toHaveTextContent("World")
    })

    it("renders iframe tag when included in content", () => {
        const { container } = render(<Content content='<iframe src="https://example.com"></iframe>' />, { wrapper: MantineProvider })
        expect(container.querySelector("iframe")).toHaveAttribute("src", "https://example.com")
    })

    it("sandboxes iframes", () => {
        const { container } = render(<Content content='<iframe src="https://example.com"></iframe>' />, { wrapper: MantineProvider })
        const sandbox = container.querySelector("iframe")?.getAttribute("sandbox") ?? ""
        expect(sandbox).toContain("allow-scripts")
        expect(sandbox).not.toContain("allow-top-navigation")
    })

    it("does not render iframes that do not point to another website", () => {
        for (const src of ["javascript:alert(1)", "data:text/html,<script>alert(1)</script>", "/rest/user/profile", window.location.href]) {
            const { container } = render(<Content content={`<iframe src="${src}"></iframe>`} />, { wrapper: MantineProvider })
            expect(container.querySelector("iframe")).toBeNull()
        }
    })

    it("does not render unsupported tags", () => {
        const { container } = render(<Content content='<script>alert("test")</script>' />, { wrapper: MantineProvider })
        expect(container.querySelector("script")).toBeNull()
    })
})
